/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.http.HttpRequest;
import io.micronaut.logging.LoggingSystem;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.python.embedding.GraalPyResources;
import org.graalvm.python.embedding.VirtualFileSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class GraalPyContextFactoryTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void wrapperMetadataDoesNotRediscoverTargetTypeMappings() throws IOException {
        ClassLoader classLoader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                assertFalse(name.contains(TargetTypeMapping.class.getName()),
                    "TargetTypeMapping discovery belongs to host access setup, not wrapper metadata");
                return super.getResources(name);
            }
        };
        try (Engine engine = GraalPyEngineFactory.buildPythonEngine();
             Context context = GraalPyContextFactory.buildContext(HostAccess.ALL, engine, classLoader)) {
            assertEquals(2, context.eval(PYTHON, "1 + 1").asInt());
        }
    }

    @Test
    void loadsMainFromTheConfiguredVfsMountPoint() throws IOException {
        ClassLoader classLoader = getClass().getClassLoader();
        System.setProperty("org.graalvm.python.vfs.allow_multiple", "true");
        System.setProperty("org.graalvm.python.vfs.multiple_vfs_checks_as_warning", "true");
        try (VirtualFileSystem vfs = VirtualFileSystem.newBuilder()
            .resourceDirectory(GraalPyContextFactory.APPLICATION_PATH)
            .resourceClassLoader(classLoader)
            .unixMountPoint("/micronaut_test_vfs")
            .windowsMountPoint("Y:\\micronaut_test_vfs")
            .build();
             Context context = GraalPyResources.contextBuilder(vfs).build()) {
            PolyglotException exception = assertThrows(PolyglotException.class, () ->
                GraalPyContextFactory.evaluateMain(classLoader, "failing_main.py", context, vfs));
            assertTrue(exception.getMessage().contains("failing_main.py refuses to load"), exception.getMessage());
            assertEquals(Path.of(vfs.getMountPoint(), "src", "failing_main.py").toString(),
                context.eval(PYTHON, "import sys; sys.modules['__main__'].__file__").asString());
        }
    }

    @Test
    void resolvesActiveVirtualEnvExecutableWithoutPyenvVersion() throws IOException {
        Path executable = temporaryDirectory.resolve(".venv/bin/python");
        Files.createDirectories(executable.getParent());
        Files.writeString(executable, "");

        assertEquals(
            executable,
            GraalPyContextFactory.resolveVirtualEnvExecutable(Map.of("VIRTUAL_ENV", temporaryDirectory.resolve(".venv").toString())).orElseThrow()
        );
    }

    @Test
    void ignoresMissingVirtualEnvExecutable() {
        assertTrue(GraalPyContextFactory.resolveVirtualEnvExecutable(Map.of("VIRTUAL_ENV", temporaryDirectory.resolve(".venv").toString())).isEmpty());
    }

    @Test
    void ignoresBlankVirtualEnv() {
        assertTrue(GraalPyContextFactory.resolveVirtualEnvExecutable(Map.of("VIRTUAL_ENV", " ")).isEmpty());
    }

    @Test
    void inheritsVirtualEnvIntoGuestPython() throws IOException {
        String virtualEnv = System.getenv("VIRTUAL_ENV");
        assumeTrue(virtualEnv != null && !virtualEnv.isBlank());

        PythonContextRuntime.setReuseContext(false);
        PythonContextRuntime.resetContext();
        try (Context context = GraalPyContextFactory.bootstrapReusableContext(getClass().getClassLoader())) {
            assertEquals(virtualEnv, context.eval(PYTHON, "import os; os.environ.get('VIRTUAL_ENV')").asString());
        } finally {
            PythonContextRuntime.setReuseContext(false);
            PythonContextRuntime.resetContext();
        }
    }

    @Test
    void aReusableContextSharesItsEngineWithTheApplication() throws IOException {
        PythonContextRuntime.setReuseContext(false);
        PythonContextRuntime.resetContext();
        try (Context context = GraalPyContextFactory.bootstrapReusableContext(getClass().getClassLoader())) {
            try (ApplicationContext applicationContext = ApplicationContext.run(Map.of("micronaut.python.pool.enabled", true, "micronaut.python.pool.size", 1))) {
                assertSame(context.getEngine(), applicationContext.getBean(Engine.class), "the pool must compile against the bootstrap engine");
                assertSame(context, applicationContext.getBean(Context.class));
                Integer pooledSum = applicationContext.getBean(PythonContextExecutor.class).withContext(pooled -> pooled.eval(PYTHON, "1 + 2").asInt());
                assertEquals(3, pooledSum);
            }
            assertEquals(4, context.eval(PYTHON, "2 + 2").asInt(), "closing the application must not close the shared engine");
        } finally {
            PythonContextRuntime.setReuseContext(false);
            PythonContextRuntime.resetContext();
        }
    }

    @Test
    void hostClassLookupIsUnrestrictedByDefault() {
        try (ApplicationContext applicationContext = ApplicationContext.run()) {
            Context context = applicationContext.getBean(Context.class);
            assertTrue(applicationContext.getBean(GraalPyContextConfiguration.class).getHostClassLookup().isEmpty());
            // a class outside the JDK, Jakarta and framework packages: visible without configuration
            assertTrue(context.eval(PYTHON, "import java\njava.type('org.slf4j.LoggerFactory')").isMetaObject());
            assertTrue(context.eval(PYTHON, "java.type('org.graalvm.polyglot.Value')").isMetaObject());
        }
    }

    @Test
    void hostClassLookupCanBeRestrictedToPackages() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "graalpy.context.host-class-lookup", List.of("com.example", "org.slf4j.Logger")
        ))) {
            Context context = applicationContext.getBean(Context.class);
            assertEquals(List.of("com.example", "org.slf4j.Logger"), applicationContext.getBean(GraalPyContextConfiguration.class).getHostClassLookup());
            assertTrue(context.eval(PYTHON, "import java\njava.type('java.util.ArrayList')()").hasArrayElements());
            assertEquals("a", context.eval(PYTHON, "java.type('io.micronaut.core.util.StringUtils').trimToNull(' a ')").asString());
            assertTrue(context.eval(PYTHON, "java.type('org.slf4j.Logger')").isMetaObject(), "a class named exactly is visible");
            PolyglotException blocked = assertThrows(PolyglotException.class,
                () -> context.eval(PYTHON, "java.type('org.slf4j.LoggerFactory')"));
            assertTrue(blocked.getMessage().contains("org.slf4j.LoggerFactory"), blocked.getMessage());
        }
    }

    @Test
    void aBuilderSettingTheContextFactoryFixesIsRejectedRatherThanIgnored() {
        for (String setting : List.of(
            "allow-experimental-options",
            "allow-create-process",
            "allow-environment-access",
            "allow-value-sharing",
            "allow-polyglot-access",
            "allow-host-class-lookup",
            "engine",
            "log-handler"
        )) {
            String property = "graalpy.context." + setting;
            // the context is built at startup, which fails
            RuntimeException failure = assertThrows(RuntimeException.class, () -> ApplicationContext.run(Map.of(property, "false")).close(), property);
            Throwable cause = failure;
            while (cause != null && !(cause instanceof ConfigurationException)) {
                cause = cause.getCause();
            }
            assertNotNull(cause, () -> property + " failed with " + failure);
            assertTrue(cause.getMessage().contains(property), cause.getMessage());
        }
    }

    @Test
    void aBuilderSettingTheContextFactoryLeavesAloneStillApplies() {
        // allowed, a Python thread starts, runs its target and joins
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of("graalpy.context.allow-create-thread", true))) {
            Context context = applicationContext.getBean(Context.class);
            Value ran = context.eval(PYTHON, """
                import threading
                ran = []
                t = threading.Thread(target=lambda: ran.append(threading.current_thread() is not threading.main_thread()))
                t.start()
                t.join()
                ran
                """);
            assertEquals(1, ran.getArraySize());
            assertTrue(ran.getArrayElement(0).asBoolean(), "the target ran on the new thread");
        }
        // refused, starting one fails
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of("graalpy.context.allow-create-thread", false))) {
            Context context = applicationContext.getBean(Context.class);
            PolyglotException refused = assertThrows(PolyglotException.class,
                () -> context.eval(PYTHON, "import threading\nt = threading.Thread(target=lambda: None)\nt.start()\nt.join()"));
            assertTrue(refused.getMessage().toLowerCase(java.util.Locale.ROOT).contains("thread"), refused.getMessage());
        }
    }

    @Test
    void restrictedHostClassLookupAllowsArraysOfVisibleComponentTypes() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "graalpy.context.host-class-lookup", List.of("com.example", "org.slf4j.Logger")
        ))) {
            Context context = applicationContext.getBean(Context.class);
            // primitive arrays are always visible, for example as a body type token for the HTTP client
            assertEquals(byte[].class, context.eval(PYTHON, "import java\njava.type('byte[]')").asHostObject());
            assertEquals(int[][].class, context.eval(PYTHON, "java.type('int[][]')").asHostObject());
            assertEquals(3, context.eval(PYTHON, "java.type('byte[]')(3)").getArraySize());
            // an array is visible when its component type is
            assertEquals(String[].class, context.eval(PYTHON, "java.type('java.lang.String[]')").asHostObject());
            assertEquals(org.slf4j.Logger[][].class, context.eval(PYTHON, "java.type('org.slf4j.Logger[][]')").asHostObject());
            PolyglotException blocked = assertThrows(PolyglotException.class,
                () -> context.eval(PYTHON, "java.type('org.slf4j.LoggerFactory[]')"));
            assertTrue(blocked.getMessage().contains("org.slf4j.LoggerFactory"), blocked.getMessage());
        }
    }

    @Test
    void hostClassFilterMatchesArrayNames() {
        GraalPyContextConfiguration configuration = new GraalPyContextConfiguration();
        configuration.setHostClassLookup(List.of("com.example"));
        Predicate<String> filter = configuration.hostClassFilter();
        // Truffle checks "byte[]" and then its component "byte"; JVM descriptors match the same way
        for (String allowed : List.of("byte", "byte[]", "boolean[][]", "[B", "[[I", "com.example.Foo[]", "[Lcom.example.Foo;", "[Ljava.lang.String;", "java.lang.String[]")) {
            assertTrue(filter.test(allowed), allowed);
        }
        for (String denied : List.of("org.other.Foo[]", "[Lorg.other.Foo;", "bytes", "byte[", "[", "[X", "[L;", "[Lcom.example.Foo", "com.examples.Foo[]")) {
            assertFalse(filter.test(denied), denied);
        }
    }

    @Test
    void javaObjectsAnswerToKeywordSafeMemberAliases() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1,
            // the registration needs java.lang.Object even when host class lookup is narrowed
            "graalpy.context.host-class-lookup", List.of("io.micronaut.context.python")
        ))) {
            Context context = applicationContext.getBean(Context.class);
            context.getBindings(PYTHON).putMember("factory", new KeywordFactory());
            // a builder returned from Java, never seen by the compiler
            assertEquals("from=x@y", context.eval(PYTHON, "factory.builder().from_('x@y').build()").asString());
            assertEquals("a&b", context.eval(PYTHON, "factory.spec('a').and_(factory.spec('b')).is_()").asString());
            assertEquals("from=null", context.eval(PYTHON, "factory.builder().build()").asString(), "regular members are untouched");
            assertTrue(context.eval(PYTHON, "b = factory.builder(); hasattr(b, 'from_') and hasattr(b, 'from') and not hasattr(b, 'nope_')").asBoolean());
            assertEquals("from=explicit", context.eval(PYTHON, "getattr(factory.builder(), 'from')('explicit').build()").asString(), "the explicit spelling keeps working");
            assertEquals("really from_", context.eval(PYTHON, "factory.literal().from_").asString(), "a member really called from_ wins");
            assertEquals("really from", context.eval(PYTHON, "getattr(factory.literal(), 'from')").asString());
            PolyglotException missing = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, "factory.builder().missing_()"));
            assertTrue(missing.getMessage().contains("foreign object has no attribute 'missing_'"), missing.getMessage());
            PolyglotException missingKeyword = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, "factory.spec('a').while_()"));
            assertTrue(missingKeyword.getMessage().contains("foreign object has no attribute 'while_'"), "the alias the caller used is reported: " + missingKeyword.getMessage());

            // pooled contexts are bootstrapped the same way
            String pooled = applicationContext.getBean(PythonContextExecutor.class).withContext(pooledContext -> {
                pooledContext.getBindings(PYTHON).putMember("factory", new KeywordFactory());
                return pooledContext.eval(PYTHON, "factory.spec('p').or_(factory.spec('q')).is_()").asString();
            });
            assertEquals("p|q", pooled);
        }
    }

    @Test
    void interopTypesAreRegisteredAtBootstrapWithoutAJavaImport() {
        // the dataclass wrapper comes from __micronaut_java_imports_dataclasses_test.py of the test virtual file system
        try (ApplicationContext applicationContext = ApplicationContext.run()) {
            Context context = applicationContext.getBean(Context.class);
            // nothing in this context read the manifests through a Java import; the bootstrap registered them
            assertTrue(context.eval(PYTHON, """
                import sys
                imports = sys.modules['micronaut_java_imports']
                imports._micronaut_java_imports_cache is None and \\
                    'io.micronaut.context.python.GraalPyContextFactoryTest$DataclassWrapper' in imports._micronaut_interop_types
                """).asBoolean());
        }
    }

    @Test
    void aPickledBuildCallReadsBackInAContextNoApplicationModuleRanIn() {
        // what the compiled sources bind the names of pyronaut.build to: a build call or a switch pickled in one
        // context reads back as the runtime module's in another, which imports the module as it unpickles
        String pickled;
        try (ApplicationContext applicationContext = ApplicationContext.run()) {
            pickled = applicationContext.getBean(Context.class).eval(PYTHON, """
                import base64, pickle
                from micronaut_pyronaut_build import CompileStatic, Dependency
                base64.b64encode(pickle.dumps(({Dependency: 'handler'}, CompileStatic))).decode()
                """).asString();
        }
        try (ApplicationContext applicationContext = ApplicationContext.run()) {
            Context context = applicationContext.getBean(Context.class);
            context.getBindings(PYTHON).putMember("pickled", pickled);
            assertFalse(context.eval(PYTHON, "import sys; 'micronaut_pyronaut_build' in sys.modules").asBoolean());
            assertTrue(context.eval(PYTHON, """
                import base64, pickle, sys
                table, switch = pickle.loads(base64.b64decode(pickled))
                runtime = sys.modules['micronaut_pyronaut_build']
                list(table.items()) == [(runtime.Dependency, 'handler')] and switch is runtime.CompileStatic
                """).asBoolean());
        }
    }

    @Test
    void aReloadOfTheRuntimeModuleKeepsTheBuildCallsTheApplicationHolds() {
        // a reused context's reset reloads every module of the context with importlib.reload, the runtime module of
        // pyronaut.build included (the reset swallows what a reload raises and reloads the standard library first, so
        // which modules it reaches varies; the reload is run here as it runs it): what a module imported before holds
        // stays the build call hold tells apart, and pickles as itself
        try (ApplicationContext applicationContext = ApplicationContext.run()) {
            Context context = applicationContext.getBean(Context.class);
            context.eval(PYTHON, """
                import importlib, pickle, sys
                from micronaut_pyronaut_build import Dependency as held_dependency, CompileStatic as held_switch
                from micronaut_pyronaut_build import hold as held_hold
                # the reload runs the module's source again, which imports threading again
                sys.modules['micronaut_pyronaut_build'].threading = None
                importlib.reload(sys.modules['micronaut_pyronaut_build'])
                """);
            assertTrue(context.eval(PYTHON, "sys.modules['micronaut_pyronaut_build'].threading is not None").asBoolean(),
                "the module's source ran again");
            assertTrue(context.eval(PYTHON, """
                runtime = sys.modules['micronaut_pyronaut_build']
                (held_dependency is runtime.Dependency and held_switch is runtime.CompileStatic
                    and not held_hold(held_dependency) and not runtime.hold(held_dependency)
                    and next(iter(pickle.loads(pickle.dumps({held_dependency: 'handler'})))) is held_dependency)
                """).asBoolean());
        }
    }

    /**
     * Stands for the Java wrapper of a Python dataclass in the test manifest.
     */
    public static final class DataclassWrapper {
    }

    @Test
    void javaInstancesOfferReadOnlyPropertiesAndSnakeCaseMethods() {
        // the names come from META-INF/pyronaut/java-instance-members.tsv of the test resources, read once
        // for the class loader; it also names a class the class path lacks, which matches no receiver
        try (ApplicationContext applicationContext = ApplicationContext.builder().properties(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        )).start()) {
            Context context = applicationContext.getBean(Context.class);
            context.getBindings(PYTHON).putMember("members", new InstanceMembers());
            context.getBindings(PYTHON).putMember("request", HttpRequest.GET("/"));
            context.getBindings(PYTHON).putMember("original_request", HttpRequest.GET("/"));
            assertEquals(8080, context.eval(PYTHON, "members.port").asInt());
            assertEquals("Ada", context.eval(PYTHON, "members.name").asString());
            assertTrue(context.eval(PYTHON, "members.ready").asBoolean());
            assertEquals("HTTP", context.eval(PYTHON, "members.http_status").asString());
            assertEquals("HTTP", context.eval(PYTHON, "members.get_http_status()").asString());
            assertEquals("text:x", context.eval(PYTHON, "members.with_value('x')").asString());
            assertEquals("number:7", context.eval(PYTHON, "members.with_value(7)").asString());
            assertEquals("text:x", context.eval(PYTHON, "members.withValue('x')").asString());
            assertEquals("Basic dXNlcjpwYXNz", context.eval(PYTHON,
                "request.basic_auth('user', 'pass').getHeaders().get('Authorization')").asString());
            assertEquals("Basic dXNlcjpvbGQ=", context.eval(PYTHON,
                "original_request.basicAuth('user', 'old').getHeaders().get('Authorization')").asString());
            assertTrue(context.eval(PYTHON, """
                not any(hasattr(members, name) for name in ('url', 'get_url', 'wrong', 'void', 'static_value', 'get_static_value', 'mixed_value', 'not_boolean', 'class'))
                """).asBoolean());
            assertEquals("literal", context.eval(PYTHON, "members.literal_name").asString());
            assertEquals("literal method", context.eval(PYTHON, "members.literal_value()").asString());
            assertThrows(PolyglotException.class, () -> context.eval(PYTHON, "members.name = 'Grace'"));
            assertEquals("Ada", context.eval(PYTHON, "members.getName()").asString());
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> context.eval(PYTHON, "members.failure"));
            assertEquals("getter failed", failure.getMessage());
            assertThrows(PolyglotException.class, () -> context.eval(PYTHON, "members.with_value()"));
            // a name a registered subtype blocks is no alias of its implementations; the other names still are
            assertEquals("GET", context.eval(PYTHON, "request.method_name").asString());
            assertFalse(context.eval(PYTHON, "hasattr(request, 'path')").asBoolean());
            // the names are shared by the contexts of the class loader, not held by each one
            assertSame(PythonJavaInstanceMembers.of(applicationContext.getClassLoader()),
                PythonJavaInstanceMembers.of(applicationContext.getClassLoader()));

            int pooled = applicationContext.getBean(PythonContextExecutor.class).withContext(pooledContext -> {
                pooledContext.getBindings(PYTHON).putMember("members", new InstanceMembers());
                return pooledContext.eval(PYTHON, "members.port").asInt();
            });
            assertEquals(8080, pooled);
        }
    }

    public static final class InstanceMembers {
        private String name = "Ada";

        @SuppressWarnings("java:S116")
        public final String literal_name = "literal";

        public int getPort() {
            return 8080;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public boolean isReady() {
            return true;
        }

        public String isNotBoolean() {
            return "not a getter";
        }

        public String getHTTPStatus() {
            return "HTTP";
        }

        public String getURL() {
            return "URL";
        }

        public String getUrl() {
            return "Url";
        }

        public String getLiteralName() {
            return "getter";
        }

        @SuppressWarnings("java:S100")
        public String literal_value() {
            return "literal method";
        }

        public String literalValue() {
            return "camel method";
        }

        public String withValue(String value) {
            return "text:" + value;
        }

        public String withValue(int value) {
            return "number:" + value;
        }

        public String getWrong(int value) {
            return "wrong:" + value;
        }

        public void getVoid() {
            // Intentionally empty: a zero-argument void method is not a property getter.
        }

        public static String getStaticValue() {
            return "static";
        }

        public String mixedValue(String value) {
            return value;
        }

        public static int mixedValue(int value) {
            return value;
        }

        public String getFailure() {
            throw new IllegalStateException("getter failed");
        }
    }

    @Test
    void javaStagesAndPublishersReturnedByAnyJavaCallAreAwaitable() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            Context context = applicationContext.getBean(Context.class);
            Value coroutine = context.eval(PYTHON, """
                import java
                CompletableFuture = java.type("java.util.concurrent.CompletableFuture")
                Mono = java.type("reactor.core.publisher.Mono")
                IllegalStateException = java.type("java.lang.IllegalStateException")
                async def call():
                    values = [
                        await CompletableFuture.completedFuture("future"),
                        await Mono.just("mono").toFuture(),
                        await Mono.just("publisher"),
                    ]
                    try:
                        await Mono.error(IllegalStateException("failed")).toFuture()
                    except IllegalStateException as e:
                        values.append(e.getMessage())
                    return ",".join(values)
                call
                """).execute();

            CompletionStage<?> stage = PythonAsyncioRuntime.toCompletionStage(coroutine);
            assertEquals("future,mono,publisher,failed", stage.toCompletableFuture().get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void javaExceptionsAreCaughtByExceptException() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            Context context = applicationContext.getBean(Context.class);
            context.getBindings(PYTHON).putMember("thrower", new Thrower());
            context.eval(PYTHON, """
                import java
                Integer = java.type("java.lang.Integer")
                NumberFormatException = java.type("java.lang.NumberFormatException")
                IOException = java.type("java.io.IOException")

                def outcome(action):
                    try:
                        try:
                            action()
                        except Exception:
                            return "Exception"
                    except BaseException:
                        return "BaseException"
                    return "none"

                def raise_(error):
                    raise error

                def caught(action):
                    try:
                        action()
                    except BaseException as e:
                        return e
                """);

            // an unchecked exception of a Java call, a checked one, and one raised by Python code
            assertEquals("Exception", context.eval(PYTHON, "outcome(lambda: Integer.parseInt('nope'))").asString());
            assertEquals("Exception", context.eval(PYTHON, "outcome(lambda: thrower.ioException('unreachable'))").asString());
            assertEquals("Exception", context.eval(PYTHON, "outcome(lambda: raise_(IOException('raised by Python')))").asString());
            assertTrue(context.eval(PYTHON, "e = caught(lambda: Integer.parseInt('nope')); isinstance(e, Exception) and isinstance(e, BaseException)").asBoolean());
            assertTrue(context.eval(PYTHON, "isinstance(e, NumberFormatException) and e.getMessage() == 'For input string: \"nope\"'").asBoolean(),
                "the exception remains the Java exception");
            assertTrue(context.eval(PYTHON, "'nope' in str(e)").asBoolean());
            assertTrue(context.eval(PYTHON, "isinstance(IOException('constructed'), Exception)").asBoolean());
            assertTrue(context.eval(PYTHON, "not isinstance(e, ValueError)").asBoolean(), "only Exception, not a specific Python error");

            // a Java exception type still selects its except clause
            assertEquals("IOException", context.eval(PYTHON, """
                try:
                    thrower.ioException('selected')
                except NumberFormatException:
                    selected = 'NumberFormatException'
                except IOException:
                    selected = 'IOException'
                selected
                """).asString());

            // a java.lang.Error is a BaseException only, like KeyboardInterrupt, SystemExit and GeneratorExit
            assertEquals("BaseException", context.eval(PYTHON, "outcome(lambda: thrower.error('fatal'))").asString());
            assertTrue(context.eval(PYTHON, "e = caught(lambda: thrower.error('fatal')); isinstance(e, BaseException) and not isinstance(e, Exception)").asBoolean());
            assertEquals("BaseException", context.eval(PYTHON, "outcome(lambda: raise_(KeyboardInterrupt()))").asString());
            assertEquals("BaseException", context.eval(PYTHON, "outcome(lambda: raise_(SystemExit(1)))").asString());
            assertEquals("BaseException", context.eval(PYTHON, "outcome(lambda: raise_(GeneratorExit()))").asString());

            // the exception chains, and reaches Java as the host exception it is
            assertTrue(context.eval(PYTHON, """
                def wrap():
                    try:
                        Integer.parseInt('nope')
                    except Exception as e:
                        raise RuntimeError('wrapped') from e
                w = caught(wrap)
                isinstance(w, RuntimeError) and isinstance(w.__cause__, NumberFormatException)
                """).asBoolean());
            NumberFormatException rethrown = assertThrows(NumberFormatException.class, () -> context.eval(PYTHON, """
                try:
                    Integer.parseInt('nope')
                except Exception:
                    raise
                """));
            assertEquals("For input string: \"nope\"", rethrown.getMessage());

            // pooled contexts are bootstrapped the same way
            boolean pooled = applicationContext.getBean(PythonContextExecutor.class).withContext(pooledContext -> pooledContext.eval(PYTHON, """
                import java
                try:
                    java.type("java.lang.Integer").parseInt("nope")
                    result = False
                except Exception:
                    result = True
                result
                """).asBoolean());
            assertTrue(pooled);
        }
    }

    public static final class Thrower {
        public void ioException(String message) throws IOException {
            throw new IOException(message);
        }

        public void error(String message) {
            throw new AssertionError(message);
        }
    }

    public static final class KeywordFactory {
        public KeywordBuilder builder() {
            return new KeywordBuilder();
        }

        public KeywordSpec spec(String name) {
            return new KeywordSpec(name);
        }

        public KeywordLiteral literal() {
            return new KeywordLiteral();
        }
    }

    public static final class KeywordLiteral {
        public final String from = "really from";
        // Deliberately keeps the keyword-suffixed name to verify that a real member wins over the alias.
        @SuppressWarnings("java:S116")
        public final String from_ = "really from_";
    }

    public static final class KeywordBuilder {
        private String from;

        public KeywordBuilder from(String from) {
            this.from = from;
            return this;
        }

        public String build() {
            return "from=" + from;
        }
    }

    public record KeywordSpec(String name) {
        public KeywordSpec and(KeywordSpec other) {
            return new KeywordSpec(name + "&" + other.name);
        }

        public KeywordSpec or(KeywordSpec other) {
            return new KeywordSpec(name + "|" + other.name);
        }

        public String is() {
            return name;
        }
    }

    @Test
    void bootstrapContextOptionsOverrideTheInferredLogLevel() {
        PythonContextRuntime.setReuseContext(false);
        PythonContextRuntime.resetContext();
        try {
            PolyglotException exception = assertThrows(PolyglotException.class, () ->
                GraalPyContextFactory.bootstrapReusableContext(
                    getClass().getClassLoader(),
                    Map.of(GraalPyContextConfiguration.LOG_LEVEL_OPTION, "INVALID")
                )
            );
            assertTrue(exception.getMessage().contains("INVALID"), exception.getMessage());
        } finally {
            PythonContextRuntime.setReuseContext(false);
            PythonContextRuntime.resetContext();
        }
    }

    @Test
    void explicitLogLevelWinsRegardlessOfConfigurationOrder() {
        GraalPyContextConfiguration rootFirst = new GraalPyContextConfiguration();
        rootFirst.configureRootLogLevel("WARN");
        rootFirst.setOptions(Map.of(GraalPyContextConfiguration.LOG_LEVEL_OPTION, GraalPySlf4jLogHandler.POLYGLOT_LEVEL_FINE));
        assertEquals(GraalPySlf4jLogHandler.POLYGLOT_LEVEL_FINE, rootFirst.polyglotLogLevel());

        GraalPyContextConfiguration optionsFirst = new GraalPyContextConfiguration();
        optionsFirst.setOptions(Map.of(GraalPyContextConfiguration.LOG_LEVEL_OPTION, GraalPySlf4jLogHandler.POLYGLOT_LEVEL_FINE));
        optionsFirst.configureRootLogLevel("WARN");
        assertEquals(GraalPySlf4jLogHandler.POLYGLOT_LEVEL_FINE, optionsFirst.polyglotLogLevel());
    }

    @Test
    void contextLogLevelInheritsMicronautRootLevel() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            GraalPyContextConfiguration.ROOT_LOG_LEVEL_PROPERTY, "WARN"
        ))) {
            try {
                GraalPyContextConfiguration config = applicationContext.getBean(GraalPyContextConfiguration.class);
                assertEquals(GraalPySlf4jLogHandler.POLYGLOT_LEVEL_WARNING, config.polyglotLogLevel());
            } finally {
                refreshLogging(applicationContext);
            }
        }
    }

    @Test
    void contextLogLevelOptionOverridesMicronautRootLevel() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            GraalPyContextConfiguration.ROOT_LOG_LEVEL_PROPERTY, "WARN",
            GraalPyContextConfiguration.PREFIX + ".options",
            Map.of(GraalPyContextConfiguration.LOG_LEVEL_OPTION, GraalPySlf4jLogHandler.POLYGLOT_LEVEL_FINE)
        ))) {
            try {
                GraalPyContextConfiguration config = applicationContext.getBean(GraalPyContextConfiguration.class);
                assertEquals(GraalPySlf4jLogHandler.POLYGLOT_LEVEL_FINE, config.polyglotLogLevel());
            } finally {
                refreshLogging(applicationContext);
            }
        }
    }

    private static void refreshLogging(ApplicationContext applicationContext) {
        applicationContext.getBeansOfType(LoggingSystem.class).forEach(LoggingSystem::refresh);
    }

    @Test
    void importsPackagedAsyncioRuntimeFromBytecodeCache() {
        VirtualFileSystem vfs = VirtualFileSystem.newBuilder()
            .resourceDirectory(GraalPyContextFactory.APPLICATION_PATH)
            .resourceLoadingClass(GraalPyContextFactory.class)
            .build();
        try (Context context = GraalPyResources.contextBuilder(vfs).allowAllAccess(true).build()) {
            String cachePath = context.eval(PYTHON, "import micronaut_asyncio; micronaut_asyncio.__cached__").asString();

            assertTrue(cachePath.replace('\\', '/').contains("/__pycache__/micronaut_asyncio."));
            assertTrue(cachePath.endsWith(".pyc"));
        }
    }
}
