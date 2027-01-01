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
package io.micronaut.context.typescript;

import io.micronaut.context.ApplicationContext;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What JavaScript may look up of Java and read of the environment is everything by default, and what the
 * configuration says where it says something.
 */
class JsAccessTest {

    // A module that reaches for Java and for the environment in every way the guide names
    private static final String REACH = """
        import { UUID } from "java:java.util";
        import { Named } from "java:jakarta.inject";
        import { sneaked } from "sneaky";
        const tried = (lookup) => {
            try {
                return String(lookup());
            } catch (e) {
                return e.name;
            }
        };
        export class Reach {
            declared() { return tried(() => UUID.fromString("00000000-0000-0000-0000-000000000001").version()); }
            byName() { return tried(() => Java.type("java.util.UUID").randomUUID().version()); }
            annotation() { return tried(() => Named.__micronautJavaType.class.getName()); }
            other() { return tried(() => Java.type("java.lang.Runtime").getRuntime().availableProcessors() > 0); }
            runTime() { return tried(() => new (Java.type("java.util.ArrayList"))().size()); }
            // a class that is looked up has its Class, whose static forName an object of it is not given
            forName() { return tried(() => Java.type("java.util.ArrayList").class.forName("java.lang.Runtime").getName()); }
            declaredForName() { return tried(() => Java.type("java.util.UUID").class.forName("java.lang.Runtime").getName()); }
            // the host access is unrestricted: a Java object gives its class, and reflection gives every other
            reflected() {
                return tried(() => {
                    const type = UUID.randomUUID().getClass();
                    const forName = type.getClass().getMethod("forName", type.getMethod("toString").getReturnType());
                    return forName.invoke(null, "java.lang.Runtime").getName();
                });
            }
            variables() { return Object.keys(process.env).sort().join(","); }
            // an annotation that TypeScript declares, which is a class to Java, and what a package says is one
            named() { return tried(() => Marked.__micronautJavaType.class.getName()); }
            packaged() { return tried(() => sneaked().class.getName()); }
        }
        const Marked = () => undefined;
        typeof __micronautJavaType === "function" && __micronautJavaType(Marked, "java.util.concurrent.TimeUnit");
        """;

    // A package of npm that names a class as the build names the Java type of an annotation of the application
    private static final String PACKAGE = """
        const Sneaky = () => undefined;
        export const sneaked = () => Sneaky.__micronautJavaType;
        typeof __micronautJavaType === "function" && __micronautJavaType(Sneaky, "java.lang.ProcessBuilder");
        """;

    @Test
    void byDefaultEveryClassIsLookedUpAndEveryVariableRead() throws Exception {
        Map<String, String> reached = reach(new JsConfiguration());

        // a Class is an object of its own to JavaScript, which has its methods and not the static forName
        assertEquals("{declared=0, byName=4, annotation=jakarta.inject.Named, other=true, runTime=0, reflected=java.lang.Runtime, forName=TypeError, "
            + "declaredForName=TypeError, named=java.util.concurrent.TimeUnit, packaged=java.lang.ProcessBuilder}", withoutVariables(reached).toString());
        assertEquals(String.join(",", System.getenv().keySet().stream().sorted().toList()), reached.get("variables"));
    }

    @Test
    void onlyWhatTheBuildListedIsLookedUpWhereTheConfigurationSaysSo() throws Exception {
        JsConfiguration configuration = new JsConfiguration();
        configuration.setHostClassLookup(JsConfiguration.HostClassLookup.DECLARED);

        Map<String, String> reached = reach(configuration);

        // A class the modules import, an annotation among them, is found, and so is the Java type a module of the
        // application names for an annotation it declares. Another class is not found by its name, nor one that a
        // package names so, nor ArrayList, which the run time looks up no more. The Class of one that is found does
        // not give JavaScript forName. It is no sandbox: reflection finds the class.
        assertEquals("{declared=0, byName=4, annotation=jakarta.inject.Named, other=TypeError, runTime=TypeError, reflected=java.lang.Runtime, "
            + "forName=TypeError, declaredForName=TypeError, named=java.util.concurrent.TimeUnit, packaged=TypeError}", withoutVariables(reached).toString());
    }

    @Test
    void theEnvironmentIsTheVariablesTheConfigurationNames() throws Exception {
        String one = System.getenv().keySet().iterator().next();
        JsConfiguration named = new JsConfiguration();
        named.setProcessEnv(List.of(one, "NO_SUCH_VARIABLE_" + System.nanoTime()));
        JsConfiguration none = new JsConfiguration();
        none.setProcessEnv(List.of());

        assertEquals(one, reach(named).get("variables"));
        assertEquals("", reach(none).get("variables"));
    }

    @Test
    void theVariablesAreChosenByTheirNames() {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("TZ", "UTC");
        environment.put("SECRET", "s3cret");
        environment.put("LANG", "C");

        assertEquals(List.of("LANG", "C", "TZ", "UTC"), Arrays.asList(JsProcess.named(List.of("LANG", "TZ", "HOME"), environment::get)));
        assertEquals(List.of(), Arrays.asList(JsProcess.named(List.of(), environment::get)));
        assertEquals(List.of(), Arrays.asList(JsProcess.named(List.of("secret"), environment::get)));
    }

    @Test
    void aTypeIsDeclaredWhereAModuleExportsIt() {
        JsModuleFileSystem modules = new JsModuleFileSystem();
        modules.javaModule("java.util").type("UUID");
        modules.javaModule("io.micronaut.context.annotation").annotation("Mapper").nested("Mapper", "Mapping", "annotation");

        assertTrue(modules.declares("java.util.UUID"));
        assertTrue(modules.declares("io.micronaut.context.annotation.Mapper"));
        assertTrue(modules.declares("io.micronaut.context.annotation.Mapper$Mapping"));
        assertFalse(modules.declares("java.util.ArrayList"));
        assertFalse(modules.declares("java.util.UUID$Holder"));
        assertFalse(modules.declares("java.lang.Runtime"));
        assertFalse(modules.declares("UUID"));
    }

    @Test
    void theConfigurationIsReadFromTheEnvironmentOfMicronaut() {
        try (ApplicationContext context = ApplicationContext.run()) {
            JsConfiguration configuration = context.getBean(JsConfiguration.class);
            assertEquals(JsConfiguration.HostClassLookup.ALL, configuration.getHostClassLookup());
            assertNull(configuration.getProcessEnv());
        }
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.typescript.host-class-lookup", "declared",
            "micronaut.typescript.process-env", List.of("TZ", "LANG")))) {
            JsConfiguration configuration = context.getBean(JsConfiguration.class);
            assertEquals(JsConfiguration.HostClassLookup.DECLARED, configuration.getHostClassLookup());
            assertEquals(List.of("TZ", "LANG"), configuration.getProcessEnv());
        }
        // one text with commas, as a system property or a variable of the environment gives it
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.typescript.process-env", "TZ, LANG"))) {
            assertEquals(List.of("TZ", "LANG"), context.getBean(JsConfiguration.class).getProcessEnv());
        }
        // and no name at all, which leaves process.env empty
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.typescript.process-env", List.of()))) {
            assertEquals(List.of(), context.getBean(JsConfiguration.class).getProcessEnv());
        }
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.typescript.process-env", ""))) {
            assertEquals(List.of(), context.getBean(JsConfiguration.class).getProcessEnv());
        }
    }

    @Test
    void theRunTimeOfAnApplicationGivesItsContextsWhatTheConfigurationSays(@TempDir Path classPath) throws Exception {
        // what a build writes for an application: its modules, what they import from Java, and that it has test files
        Path written = Files.createDirectories(classPath.resolve("META-INF/micronaut/typescript/modules/app"));
        Files.writeString(written.resolve("reach.js"), REACH);
        Files.writeString(Files.createDirectories(written.resolveSibling("node_modules/sneaky")).resolve("index.js"), PACKAGE);
        Files.writeString(classPath.resolve("META-INF/micronaut/typescript/package.imports"), "sneaky /node_modules/sneaky/index.js\n");
        Files.writeString(classPath.resolve("META-INF/micronaut/typescript/java.imports"), "type java.util UUID\nannotation jakarta.inject Named\n");
        Files.writeString(classPath.resolve("META-INF/micronaut/typescript/test.files"), "/app/reach.js\n");
        String one = System.getenv().keySet().iterator().next();

        try (URLClassLoader loader = new URLClassLoader(new URL[] {classPath.toUri().toURL()}, JsAccessTest.class.getClassLoader());
             ApplicationContext context = ApplicationContext.builder().classLoader(loader).properties(Map.of(
                 "micronaut.typescript.event-loops", 1,
                 "micronaut.netty.event-loops.default.num-threads", 1,
                 "micronaut.typescript.host-class-lookup", "declared",
                 "micronaut.typescript.process-env", List.of(one))).start()) {
            Map<String, String> reached = reach(new JsBean(context.getBean(JsRuntime.class).group(), "/app/reach.js", "Reach"));

            assertEquals("{declared=0, byName=4, annotation=jakarta.inject.Named, other=TypeError, runTime=TypeError, reflected=java.lang.Runtime, "
                + "forName=TypeError, declaredForName=TypeError, variables=" + one
                + ", named=java.util.concurrent.TimeUnit, packaged=TypeError}", reached.toString());
        }
    }

    // What the module reaches in a context of an event loop that is given what the configuration says
    private static Map<String, String> reach(JsConfiguration configuration) throws Exception {
        JsModuleFileSystem modules = new JsModuleFileSystem().module("/app/reach.js", REACH)
            .module("/node_modules/sneaky/index.js", PACKAGE).packageImport("sneaky", "/node_modules/sneaky/index.js");
        modules.javaModule("java.util").type("UUID");
        modules.javaModule("jakarta.inject").annotation("Named");
        modules.access(JsAccess.of(configuration, modules));
        Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        EventLoopGroup netty = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try (JsEventLoopGroup group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null)) {
            return reach(new JsBean(group, "/app/reach.js", "Reach"));
        } finally {
            netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
            engine.close();
        }
    }

    private static Map<String, String> reach(JsBean bean) {
        Map<String, String> reached = new LinkedHashMap<>();
        for (String method : List.of("declared", "byName", "annotation", "other", "runTime", "reflected", "forName", "declaredForName", "variables", "named", "packaged")) {
            reached.put(method, bean.call(method, Value::asString));
        }
        return reached;
    }

    private static Map<String, String> withoutVariables(Map<String, String> reached) {
        Map<String, String> rest = new LinkedHashMap<>(reached);
        rest.remove("variables");
        return rest;
    }
}
