/*
 * Copyright 2017-2025 original authors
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

import io.micronaut.context.BeanProvider;
import io.micronaut.context.python.annotation.PythonClass;
import io.micronaut.context.reload.InPlaceResourceReloader;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.reflect.exception.InstantiationException;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ScopedValue.CallableOp;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Arrays;
import java.util.Optional;
import java.util.Objects;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;
import java.util.function.Supplier;
import org.reactivestreams.Publisher;

/**
 * Runtime coordination point for generated Python bridge classes.
 * <p>
 * This type is the static entry point of generated bridge classes: it resolves the application
 * runtime installed by {@link GraalPyContextFactory} (see {@link PythonApplicationRuntime}), resolves
 * classes and scripts from the primary context or a {@link PythonPool}, mirrors host members into
 * event-loop contexts and executes the shared Python helper functions. Execution tracking and the
 * per-context state live in {@link PythonContextRegistry}.
 *
 * @author Micronaut Team
 * @since 5.2.0
 */
@Experimental
public final class PythonContextRuntime {
    /**
     * The GraalPy language id.
     */
    public static final String PYTHON = "python";

    private static final Logger LOG = LoggerFactory.getLogger(PythonContextRuntime.class);

    private static final String NEW_UNINITIALIZED_INSTANCE = "__micronaut_new_uninitialized_instance";
    private static final String NEW_INSTANCE_OMITTING_DEFAULTS = "__micronaut_new_instance_omitting_defaults";
    private static final String ALLOCATE_INSTANCE = "__micronaut_allocate_instance";
    private static final String INITIALIZE_INSTANCE = "__micronaut_initialize_instance";
    private static final String SET_INSTANCE_PROPERTY = "__micronaut_set_instance_property";
    private static final String SET_INSTANCE_PROPERTIES = "__micronaut_set_instance_properties";
    private static final String PREPARE_INTRODUCTION = "__micronaut_prepare_introduction";
    private static final String HAS_COROUTINE_METHODS = "__micronaut_has_coroutine_methods";
    private static final String IS_PLAIN_BEAN_INSTANCE = "__micronaut_is_plain_bean_instance";
    private static final String ASYNC_FUNCTION_KIND = "__micronaut_async_function_kind";
    private static final String ENUM_MEMBER_KEY = "__micronaut_enum_member_key";
    private static final String ENUM_MEMBER = "__micronaut_enum_member";
    private static final String NONE = "__micronaut_none";
    private static final String INSTANCE_MEMBER_PREFIX = "instance:";
    /** Set (to TRUE) on the worker a pooled call was offloaded to, which runs the call itself whatever thread it is. */
    private static final ThreadLocal<@Nullable Boolean> OFFLOADED = new ThreadLocal<>();
    private static final ClassValue<Optional<PythonClassReference>> PYTHON_CLASS_REFERENCES = new ClassValue<>() {
        @Override
        protected Optional<PythonClassReference> computeValue(Class<?> type) {
            PythonClass annotation = type.getAnnotation(PythonClass.class);
            return annotation == null ? Optional.empty() : Optional.of(new PythonClassReference(
                annotation.packageName(),
                annotation.rootName(),
                annotation.nestedMemberNames(),
                annotation.displayName(),
                annotation.cacheKey()
            ));
        }
    };
    private static final String RUNTIME_MODULE_NAME = "micronaut_runtime";
    private static final String RUNTIME_MODULE_RESOURCE = "META-INF/GRAALPY-VFS/micronaut-application/src/micronaut_runtime.py";
    private static final String HOT_PATCH_MODULE_NAME = "micronaut_hot_patch";
    private static final String HOT_PATCH_MODULE_RESOURCE = "META-INF/GRAALPY-VFS/micronaut-application/src/micronaut_hot_patch.py";
    private static final String HOT_PATCH_HELPER = "__micronaut_hot_patch";
    private static final AtomicReference<@Nullable String> HOT_PATCH_MODULE_FALLBACK_SOURCE = new AtomicReference<>();
    private static final Source IMPORT_RUNTIME_MODULE_SOURCE = Source.newBuilder(PYTHON, "__import__('" + RUNTIME_MODULE_NAME + "')", "micronaut-import-runtime.py").cached(true).buildLiteral();
    /**
     * The module serving the Java packages, types and annotations the compiled Python sources import; see
     * {@link #installJavaImportFinder(Context)}.
     */
    private static final String JAVA_IMPORTS_MODULE_NAME = "micronaut_java_imports";
    private static final String JAVA_IMPORTS_MODULE_RESOURCE = "META-INF/GRAALPY-VFS/micronaut-application/src/micronaut_java_imports.py";
    private static final Source IMPORT_JAVA_IMPORTS_MODULE_SOURCE = Source.newBuilder(PYTHON, "__import__('" + JAVA_IMPORTS_MODULE_NAME + "')", "micronaut-import-java-imports.py").cached(true).buildLiteral();
    private static final AtomicReference<@Nullable String> JAVA_IMPORTS_MODULE_FALLBACK_SOURCE = new AtomicReference<>();
    /**
     * The module the compiled Python sources bind the names of {@code pyronaut.build} to at run time (its build calls
     * and compiler switches); see {@link #installJavaImportFinder(Context)}.
     */
    private static final String PYRONAUT_BUILD_MODULE_NAME = "micronaut_pyronaut_build";
    private static final String PYRONAUT_BUILD_MODULE_RESOURCE = "META-INF/GRAALPY-VFS/micronaut-application/src/micronaut_pyronaut_build.py";
    private static final AtomicReference<@Nullable String> PYRONAUT_BUILD_MODULE_FALLBACK_SOURCE = new AtomicReference<>();
    private static final String INSTALL_RUNTIME_MODULE_FINDER = "__micronaut_install_runtime_module_finder";
    /**
     * Installs a meta path finder that serves runtime modules from their classpath source when the
     * virtual file system of the context does not carry them. Going through the import system, rather
     * than publishing a module into {@code sys.modules} and executing its source afterwards, lets
     * concurrent first imports of the module wait on the per-module import lock until it is complete.
     * The finder is appended after the path finder: a module the virtual file system does carry wins.
     */
    private static final Source INSTALL_RUNTIME_MODULE_FINDER_SOURCE = Source.newBuilder(PYTHON, """
        def __micronaut_install_runtime_module_finder(name, source):
            import importlib.machinery
            import sys

            # two threads installing at once may append two finders; both serve the same sources
            for finder in sys.meta_path:
                sources = getattr(finder, 'micronaut_runtime_sources', None)
                if sources is not None:
                    sources.setdefault(name, source)
                    return

            class MicronautRuntimeModuleFinder:
                micronaut_runtime_sources = {name: source}

                def find_spec(self, fullname, path=None, target=None):
                    if fullname not in self.micronaut_runtime_sources:
                        return None
                    return importlib.machinery.ModuleSpec(fullname, self, origin=fullname + '.py')

                def create_module(self, spec):
                    return None

                def exec_module(self, module):
                    name = module.__name__
                    exec(compile(self.micronaut_runtime_sources[name], name + '.py', 'exec'), module.__dict__)

            sys.meta_path.append(MicronautRuntimeModuleFinder())
        """, "micronaut-install-runtime-module-finder.py").cached(true).buildLiteral();
    private static final AtomicReference<@Nullable String> RUNTIME_MODULE_FALLBACK_SOURCE = new AtomicReference<>();
    private static final String RELOAD_APPLICATION_MODULES = "__micronaut_reload_application_modules";

    private PythonContextRuntime() {
    }

    /**
     * The primary context of the installed application runtime.
     *
     * @return The primary context
     * @throws IllegalStateException When no application runtime is installed
     */
    public static Context getContext() {
        return PythonApplicationRuntime.require().context();
    }

    /**
     * Install the runtime of an application: its primary context and the class loader that should be
     * active when generated bridge classes enter Python from arbitrary runtime threads. This is
     * called by {@link GraalPyContextFactory} during application startup.
     *
     * @param context The primary GraalPy context
     * @param classLoader The application class loader used to build the context
     * @return The installed runtime
     */
    static PythonApplicationRuntime setContext(Context context, @Nullable ClassLoader classLoader) {
        PythonApplicationRuntime runtime = new PythonApplicationRuntime(context, classLoader);
        PythonApplicationRuntime.install(runtime);
        return runtime;
    }

    /**
     * Check if an application runtime is installed.
     *
     * @return true if the primary context is available, false otherwise
     */
    public static boolean isInitialized() {
        return PythonApplicationRuntime.current() != null;
    }

    /**
     * Whether a Python object owned by a generated stub belongs to the primary context of a running
     * application.
     * <p>
     * A stub that owns its Python object (one created through a constructor of the stub rather than
     * wrapping an existing object) creates it on first use and again when the application the object
     * was created in has shut down, that is when its runtime is no longer installed: a stub held in a
     * JVM-wide singleton, such as a service loaded once per JVM, then follows the application currently
     * running instead of failing with a cancelled execution of a closed context. An object of an
     * enclosing application stays live while a nested {@code ApplicationContext.run(...)} is the current
     * one, so the beans of the enclosing application keep their state across the nested run.
     *
     * @param value The Python object the stub holds, or {@code null} when none was created yet
     * @return {@code true} when the object belongs to the primary context of an installed runtime
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static boolean isLiveInstance(@Nullable Value value) {
        return value != null && PythonApplicationRuntime.isInstalled(value.getContext());
    }

    /**
     * Check whether the supplied context is the primary context of the installed runtime, the one a
     * generated wrapper creates its Python object in.
     * <p>
     * {@link Context#equals(Object)} compares the underlying context, so the creator instance and the
     * view returned by {@link Value#getContext()} both match the primary context.
     *
     * @param context The context to compare
     * @return {@code true} when the context is the primary runtime context
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static boolean isCurrentContext(@Nullable Context context) {
        PythonApplicationRuntime runtime = PythonApplicationRuntime.current();
        return runtime == null ? context == null : runtime.owns(context);
    }

    /**
     * Uninstall every installed application runtime, so no application is running as far as
     * generated code is concerned; with context reuse enabled it only reloads the application
     * modules of the primary context, so that the next run of the application in that context
     * executes their current source. An application shutting down uninstalls its own runtime through
     * {@link GraalPyContextFactory}; this method serves tests and tooling that reset the JVM-wide
     * state between applications.
     * <p>
     * The application modules are those whose source lies under the {@code src} directory of the
     * virtual file system or under another {@code sys.path} directory outside the Python installation.
     * Built-in modules, the standard library, installed packages and the Micronaut runtime modules keep
     * their state. The classes and values of the application the context state caches are dropped, so
     * generated code resolves the reloaded ones. A module that fails to reload is logged and removed from
     * {@code sys.modules}, so the next import of it raises its error.
     */
    public static void resetContext() {
        if (!isReuseContext()) {
            PythonMain.reset();
        }
        PythonApplicationRuntime runtime = PythonApplicationRuntime.current();
        if (runtime == null) {
            return;
        }
        if (isReuseContext()) {
            reloadApplicationModules(runtime);
            return;
        }
        for (PythonApplicationRuntime uninstalled : PythonApplicationRuntime.uninstallAll()) {
            PythonContextRegistry.forgetContext(uninstalled.context());
        }
    }

    private static void reloadApplicationModules(PythonApplicationRuntime runtime) {
        Context context = runtime.context();
        Value failures;
        try {
            failures = runtime.withContextClassLoader(() -> PythonContextRegistry.withTrackedExecutionFrame(context,
                () -> helper(context, RELOAD_APPLICATION_MODULES).execute()));
        } finally {
            // the reloaded modules hold new class objects: the cached ones, and what is bound to them, are stale
            PythonContextRegistry.forgetApplicationObjects(context);
        }
        if (!LOG.isWarnEnabled()) {
            return;
        }
        for (long i = 0; i < failures.getArraySize(); i++) {
            Value failure = failures.getArrayElement(i);
            LOG.warn("Python module [{}] failed to reload; its next import executes it again:\n{}",
                failure.getArrayElement(0).asString(), failure.getArrayElement(1).asString());
        }
    }

    /**
     * If context reuse is set to true, then the context will never be cleared.
     * @param reuse tells if the context should be reused
     */
    public static void setReuseContext(boolean reuse) {
        PythonApplicationRuntime.setReuseContext(reuse);
    }

    /**
     * A reloader that patches Python modules edited in place into the contexts of the application runtime installed
     * when it reloads, as development mode's reloader does for a running application: the primary context, and the
     * pooled and event-loop ones. For tools that keep a runtime alive outside an application context, such as a test
     * runner that keeps a {@linkplain #setReuseContext reused} context between runs; the resources it takes and refuses
     * are those of {@link InPlaceResourceReloader#canReload}, as the application's reloader answers.
     *
     * @return The reloader
     * @since 5.3.0
     */
    @Experimental
    public static InPlaceResourceReloader inPlaceReloader() {
        return PythonInPlaceReloader.ofInstalledRuntime();
    }

    /**
     * Returns true if the context should be reused.
     * @return the reuse flag
     */
    public static boolean isReuseContext() {
        return PythonApplicationRuntime.isReuseContext();
    }

    /**
     * Whether generated calls must use the primary context: no pool is registered or the context is reused.
     * The runtime is installed on demand first, so a pooled entry point reached before the runtime exists
     * routes to the pool once the application has configured one.
     */
    static boolean usePrimaryContext() {
        PythonApplicationRuntime runtime = PythonApplicationRuntime.require();
        return runtime.pool() == null || PythonApplicationRuntime.isReuseContext();
    }

    /**
     * Whether an entry point that already holds a context must use that context instead of the pool:
     * no runtime is installed yet (the caller may run while the context bean is still being built),
     * no pool is registered or the context is reused.
     */
    private static boolean useGivenContext() {
        PythonApplicationRuntime runtime = PythonApplicationRuntime.current();
        return runtime == null || runtime.pool() == null || PythonApplicationRuntime.isReuseContext();
    }

    /**
     * Return the configured Python pool for package-local runtime routing.
     * <p>
     * Callers should check {@link #usePrimaryContext()} before invoking this method; a missing
     * pool means generated bridge calls must use the primary context instead.
     *
     * @return The configured PythonPool. Throws if not initialized.
     */
    static PythonPool getPythonPool() {
        PythonPool pool = PythonApplicationRuntime.require().pool();
        if (pool == null) {
            throw new IllegalStateException("PythonPool has not been initialized.");
        }
        return pool;
    }

    private static @Nullable BeanProvider<ExecutorService> pooledExecutorServiceProvider() {
        PythonApplicationRuntime runtime = PythonApplicationRuntime.current();
        return runtime == null ? null : runtime.pooledExecutorServiceProvider();
    }

    static <T> T withContextClassLoader(Supplier<T> action) {
        PythonApplicationRuntime runtime = PythonApplicationRuntime.current();
        return runtime == null ? action.get() : runtime.withContextClassLoader(action);
    }

    /**
     * Resolve the Python instance an async method of a generated wrapper runs on.
     * <p>
     * A Python bean that is not {@code @ContextPooled} -- a singleton, a prototype instance, a factory product -- is
     * one Python object in the context that created it, and its coroutines run there, on the asyncio loop that
     * context has for the calling event loop. Running them on a copy in the event-loop context instead would give
     * every event loop its own object: state the application keeps in a singleton would no longer be shared, and
     * a copy cannot be constructed faithfully anyway, as it would need every constructor argument again. Pooled
     * beans and route modules are resolved per context by the pool, event-loop contexts included.
     *
     * @param fallback The bean's Python object
     * @param classReference The Python class reference
     * @return The bean's Python object
     * @since 5.2.0
     * @deprecated The bean's own object is always used; generated code no longer needs to resolve it
     */
    @Deprecated(since = "5.2.14", forRemoval = true)
    @UsedByGeneratedCode
    public static Value asyncInstance(Value fallback, PythonClassReference classReference) {
        return fallback;
    }

    /**
     * Resolve an injected Python bean for the context of the object it is assigned to.
     * <p>
     * In the bean's own context it is the bean's Python object, as constructor injection passes it, so an async
     * method awaited there returns a coroutine of that context. In any other context the wrapper is used as it
     * is: calls through it run in the bean's context, and an async method called through it is awaited as a
     * future of the caller's loop (see {@link ValueCoercible#getMember(String)}). Introductions and scoped proxies
     * keep their Java-side interception and are not resolved.
     *
     * @param bean The generated wrapper of the bean
     * @param targetContext The context of the object the bean is assigned to
     * @return The context-local Python object, or null when the wrapper is used as it is
     */
    static @Nullable Value asyncBeanValue(ValueCoercible bean, Context targetContext) {
        Value source = bean.asPolyglotValue();
        if (PythonConversion.isNone(source) || !targetContext.equals(source.getContext())) {
            return null;
        }
        PythonClassReference classReference = pythonClassReference(bean.getClass());
        if (classReference == null) {
            return null;
        }
        return isPlainBeanInstance(source, classReference) ? source : null;
    }

    /**
     * The Python class a generated type stands for: the {@link PythonClass} annotation of the type, or of the
     * generated class it extends.
     *
     * @param type The type
     * @return The class reference, or {@code null} when the type is not generated from a Python class
     */
    static @Nullable PythonClassReference pythonClassReference(Class<?> type) {
        return PYTHON_CLASS_REFERENCES.get(type).orElse(null);
    }

    /**
     * Expose an async function of a Python object to a caller in another context.
     * <p>
     * A coroutine belongs to the context of the function that created it and only an asyncio loop of that
     * context can drive it, so a caller in another context, awaiting it on its own loop, would fail. The returned
     * function runs the coroutine in the owner's context, on that context's loop for the calling event loop, and
     * hands the caller a future of its own loop; an async generator is consumed through a publisher instead.
     *
     * @param owner The Python object the member was read from
     * @param name The member name
     * @param member The member
     * @return A function for the calling context, or {@code null} when the member is used as it is
     */
    static @Nullable Object crossContextAsyncMember(Value owner, String name, Value member) {
        Context caller = currentPolyglotContext();
        Context ownerContext = owner.getContext();
        // the context checks are host-side: a read in the owner's context makes no interop call here
        if (caller == null || caller.equals(ownerContext) || !member.canExecute()) {
            return null;
        }
        return switch (asyncFunctionKind(ownerContext, owner, name, member)) {
            case "coroutine" -> (ProxyExecutable) arguments ->
                PythonAsyncioRuntime.toAwaitable(caller, PythonAsyncioRuntime.toCompletionStage(member.execute((Object[]) arguments)));
            case "async_generator" -> (ProxyExecutable) arguments ->
                PythonAsyncioRuntime.asyncioHelper(caller, "as_async_iterable")
                    .execute(PythonAsyncioRuntime.generatorToPublisher(member.execute((Object[]) arguments)));
            default -> null;
        };
    }

    /*
     * Every call a caller in another context makes through a wrapper reads the member, so the kind is asked of the
     * guest once per Python class and member name. Not when the member is an attribute of the object itself, which
     * another object of the class need not share, nor with a reused context, which reloads its modules.
     */
    /**
     * The member of the caller's own Enum class that a member of an Enum class of another context
     * stands for: {@code module.qualname[name]} as the caller's context imports it.
     * <p>
     * An entity Java created keeps its Python object in the primary context, so a pooled route that
     * reads its Enum attribute got the member of that context, a {@code ForeignObject} that compared
     * equal to no member of the route's own class: {@code task.status == TaskStatus.DONE} was always
     * {@code False}. The answer is cached per caller context, by the foreign member.
     *
     * @param member A value of another context than the caller's
     * @param caller The context the caller runs in
     * @return The Enum member of the caller's context, or {@code null} when the value is not an Enum
     * member or the caller has no such class
     */
    static @Nullable Value enumMemberInContext(Value member, Context caller) {
        Map<Value, Value> members = PythonContextRegistry.state(caller).foreignEnumMembers;
        Value known = members.get(member);
        if (known != null) {
            return known.equals(member) ? null : known;
        }
        Value key = helper(member.getContext(), ENUM_MEMBER_KEY).execute(member);
        if (key.isNull()) {
            return null;
        }
        Value resolved;
        try {
            resolved = helper(caller, ENUM_MEMBER).execute(
                key.getArrayElement(0).asString(), key.getArrayElement(1).asString(), key.getArrayElement(2).asString());
        } catch (PolyglotException e) {
            // a class the caller cannot import (one defined in a function body, a __main__ module)
            resolved = member;
        }
        Value raced = members.putIfAbsent(member, resolved);
        if (raced != null) {
            resolved = raced;
        }
        return resolved == member ? null : resolved;
    }

    /**
     * The {@code None} of a context, which a proxy member returns for a Python {@code None} so the
     * caller reads its own {@code None} rather than a {@code ForeignNone} for a Java {@code null}, and
     * which a Java {@code null} becomes when it is assigned to an attribute of a Python object: a
     * {@code ForeignNone} is not {@code None} ({@code type(x)} is not {@code NoneType}), and
     * {@code copy.deepcopy}, and so {@code dataclasses.asdict}, cannot copy it.
     *
     * @param context The context
     * @return The {@code None} object of the context
     */
    static Value none(Context context) {
        return helper(context, NONE);
    }

    private static String asyncFunctionKind(Context context, Value owner, String name, Value member) {
        Value type = isReuseContext() ? null : owner.getMetaObject();
        Map<String, String> kinds = type == null
            ? null
            : PythonContextRegistry.state(context).asyncFunctionKinds.computeIfAbsent(type, ignored -> new ConcurrentHashMap<>());
        String kind = kinds == null ? null : kinds.get(name);
        if (kind != null) {
            return kind;
        }
        kind = helper(context, ASYNC_FUNCTION_KIND).execute(owner, name, member).asString();
        if (kind.startsWith(INSTANCE_MEMBER_PREFIX)) {
            return kind.substring(INSTANCE_MEMBER_PREFIX.length());
        }
        if (kinds != null) {
            kinds.put(name, kind);
        }
        return kind;
    }

    private static @Nullable Context currentPolyglotContext() {
        try {
            return Context.getCurrent();
        } catch (IllegalStateException e) {
            return null;
        }
    }

    private static boolean isPlainBeanInstance(Value source, PythonClassReference classReference) {
        String[] nested = classReference.nestedMemberNames();
        String qualifiedName = nested.length == 0
            ? classReference.rootName()
            : classReference.rootName() + "." + String.join(".", nested);
        return helper(source.getContext(), IS_PLAIN_BEAN_INSTANCE).execute(source, qualifiedName).asBoolean();
    }

    /*
     * An instance of a class with coroutine methods is constructed with its dependencies adapted for async code: a
     * Java bean returns awaitables for its async results, a Python bean of the same context is its Python object.
     */
    private static Object[] constructorArguments(Context context, PythonClassReference classReference, Value pythonClass, @Nullable Object[] args) {
        if (args.length == 0 || !hasCoroutineMethods(context, classReference, pythonClass)) {
            return args;
        }
        Object[] constructorArguments = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            constructorArguments[i] = PythonCoercion.asyncConstructorArgument(context, args[i]);
        }
        return constructorArguments;
    }

    private static boolean hasCoroutineMethods(Context context, PythonClassReference classReference, Value pythonClass) {
        if (isReuseContext()) {
            // a reused context reloads its modules: a class of the same name may declare other methods
            return helper(context, HAS_COROUTINE_METHODS).execute(pythonClass).asBoolean();
        }
        PythonContextRegistry.ContextState state = PythonContextRegistry.state(context);
        Boolean hasCoroutineMethods = state.coroutineClasses.get(classReference.cacheKey());
        if (hasCoroutineMethods == null) {
            hasCoroutineMethods = helper(context, HAS_COROUTINE_METHODS).execute(pythonClass).asBoolean();
            state.coroutineClasses.put(classReference.cacheKey(), hasCoroutineMethods);
        }
        return hasCoroutineMethods;
    }

    /**
     * Formerly remembered a host-side member assigned to a Python object so event-loop copies of the object could
     * mirror it. Python beans are no longer copied into event-loop contexts, so there is nothing to remember.
     *
     * @param source The Python object
     * @param name The member name
     * @param value The host value
     * @deprecated Python beans are no longer copied into event-loop contexts
     */
    @Deprecated(since = "5.2.14", forRemoval = true)
    @UsedByGeneratedCode
    public static void rememberAsyncMember(Value source, String name, @Nullable Object value) {
        // nothing to remember: see asyncInstance
    }

    /**
     * The context to answer in when this thread is already executing in one, or {@code null} when
     * the caller should choose one.
     *
     * <p>An entered context beats every other choice, the event loop's included: a loop is found per
     * thread rather than per context, so on a thread that has entered a pooled context the two can
     * name different contexts, and a value has to belong to the context that called in.
     *
     * <p>Every context-choosing entry point below consults this first. {@link PythonPool} makes the
     * same check before it borrows, so forgetting it here answers in the wrong context rather than
     * deadlocking -- both are wrong, and the pool's guard is the one that cannot be missed.
     *
     * @return The entered context, or {@code null}
     */
    static @Nullable Context enteredContext() {
        return PythonContextRegistry.currentContext();
    }






    /**
     * Obtain a pooled Python class instance (per-context cached).
     *
     * @param classReference The Python class reference
     * @return The pooled class instance (Value) from some context
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value findPooledClass(PythonClassReference classReference) {
        if (usePrimaryContext()) {
            // the primary context is shared: the load runs inside a frame of it
            return withPrimaryContextValue(context -> pooledClassInstance(classReference, context));
        }
        Context entered = enteredContext();
        if (entered != null) {
            return getPythonPool().getClass(entered, classReference);
        }
        PythonEventLoop eventLoop = PythonAsyncioRuntime.currentEventLoopForContext();
        if (eventLoop != null) {
            // the load, and any injection the context is behind on, are guest work of the loop's context
            PythonPool pool = getPythonPool();
            Context context = pool.getEventLoopContext(eventLoop);
            return PythonContextRegistry.withTrackedExecutionFrame(context, () -> pool.getEventLoopClass(eventLoop, classReference));
        }
        return getPythonPool().getAnyClass(classReference);
    }

    /**
     * Obtain a pooled Python class instance from a specific context.
     *
     * @param classReference The Python class reference
     * @param context The context
     * @return The pooled class instance (Value)
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value findPooledClass(PythonClassReference classReference, Context context) {
        // the caller owns the context (a borrowed pooled context, its loop's context); the load is
        // still counted as an execution so a close waits for it
        return PythonContextRegistry.withExecutionFrame(context, () -> useGivenContext()
            ? pooledClassInstance(classReference, context)
            : getPythonPool().getClass(context, classReference));
    }

    /**
     * Execute a function with a borrowed pooled class instance.
     *
     * @param classReference The Python class reference
     * @param fn Function receiving the pooled Value
     * @param <T> Result type returned by the function
     * @return Result returned from the function
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static <T> T withPooled(PythonClassReference classReference, java.util.function.Function<Value, T> fn) {
        if (shouldOffloadPooledExecution()) {
            return offloadPooledExecution(() -> withPooled(classReference, fn));
        }
        if (usePrimaryContext()) {
            return withPrimaryContextValue(context -> fn.apply(pooledClassInstance(classReference, context)));
        }
        Context entered = enteredContext();
        if (entered != null) {
            return fn.apply(getPythonPool().getClass(entered, classReference));
        }
        PythonEventLoop eventLoop = PythonAsyncioRuntime.currentEventLoopForContext();
        if (eventLoop != null) {
            // the load and the callback run in a tracked frame of the event-loop context: a close
            // waits for them and cannot be revived by them
            PythonPool pool = getPythonPool();
            Context context = pool.getEventLoopContext(eventLoop);
            return PythonContextRegistry.withTrackedExecutionFrame(context, () -> fn.apply(pool.getEventLoopClass(eventLoop, classReference)));
        }
        return getPythonPool().withClass(classReference, fn);
    }










    /**
     * Obtain a pooled Python script/module object.
     *
     * @param packageName The Python package
     * @param scriptName The script/module name
     * @return A pooled script Value
     */
    @UsedByGeneratedCode
    public static Value findPooledScript(String packageName, String scriptName) {
        if (usePrimaryContext()) {
            return withPrimaryContext(context -> findScript(packageName, scriptName, context));
        }
        Context entered = enteredContext();
        if (entered != null) {
            return getPythonPool().getScript(entered, packageName, scriptName);
        }
        PythonEventLoop eventLoop = PythonAsyncioRuntime.currentEventLoopForContext();
        if (eventLoop != null) {
            PythonPool pool = getPythonPool();
            Context context = pool.getEventLoopContext(eventLoop);
            return PythonContextRegistry.withTrackedExecutionFrame(context, () -> pool.getEventLoopScript(eventLoop, packageName, scriptName));
        }
        return getPythonPool().getAnyScript(packageName, scriptName);
    }

    /**
     * Obtain a pooled Python script/module object from a specific context.
     *
     * @param packageName The Python package
     * @param scriptName The script/module name
     * @param context The context
     * @return A pooled script Value
     */
    @UsedByGeneratedCode
    public static Value findPooledScript(String packageName, String scriptName, Context context) {
        return PythonContextRegistry.withExecutionFrame(context, () -> useGivenContext()
            ? findScript(packageName, scriptName, context)
            : getPythonPool().getScript(context, packageName, scriptName));
    }

    /**
     * Execute a function with a borrowed pooled script/module object.
     *
     * @param packageName The package
     * @param scriptName The script name
     * @param fn Function receiving the script Value
     * @param <T> Result type returned by the function
     * @return Result returned from the function
     */
    @UsedByGeneratedCode
    public static <T> T withPooledScript(String packageName, String scriptName, java.util.function.Function<Value, T> fn) {
        if (shouldOffloadPooledExecution()) {
            return offloadPooledExecution(() -> withPooledScript(packageName, scriptName, fn));
        }
        if (usePrimaryContext()) {
            return withPrimaryContext(context -> fn.apply(findScript(packageName, scriptName, context)));
        }
        Context entered = enteredContext();
        if (entered != null) {
            return fn.apply(getPythonPool().getScript(entered, packageName, scriptName));
        }
        PythonEventLoop eventLoop = PythonAsyncioRuntime.currentEventLoopForContext();
        if (eventLoop != null) {
            PythonPool pool = getPythonPool();
            Context context = pool.getEventLoopContext(eventLoop);
            return PythonContextRegistry.withTrackedExecutionFrame(context, () -> fn.apply(pool.getEventLoopScript(eventLoop, packageName, scriptName)));
        }
        return getPythonPool().withScript(packageName, scriptName, fn);
    }

    /**
     * Create a wrapper for a Python value that is evaluated and cached in each pooled context.
     *
     * @param expression The Python expression or statements to evaluate
     * @return A pooled value wrapper
     * @since 5.2.0
     */
    public static PooledValue withPooledValue(String expression) {
        return new PooledValue() {
            @Override
            public <T> T withValue(java.util.function.Function<Value, T> callback) {
                return PythonContextRuntime.withPooledValue(expression, callback);
            }
        };
    }

    /**
     * Execute a callback with a Python value evaluated and cached in a borrowed pooled context.
     *
     * @param expression The Python expression or statements to evaluate
     * @param fn Function receiving the pooled value
     * @param <T> Result type returned by the function
     * @return Result returned from the function
     * @since 5.2.0
     */
    public static <T> T withPooledValue(String expression, java.util.function.Function<Value, T> fn) {
        if (shouldOffloadPooledExecution()) {
            return offloadPooledExecution(() -> withPooledValue(expression, fn));
        }
        if (usePrimaryContext()) {
            return withPrimaryContext(context -> fn.apply(getOrCreateValue(context, expression)));
        }
        Context entered = enteredContext();
        if (entered != null) {
            return fn.apply(getPythonPool().getValue(entered, expression));
        }
        PythonEventLoop eventLoop = PythonAsyncioRuntime.currentEventLoopForContext();
        if (eventLoop != null) {
            PythonPool pool = getPythonPool();
            Context context = pool.getEventLoopContext(eventLoop);
            return PythonContextRegistry.withTrackedExecutionFrame(context, () -> fn.apply(pool.getValue(context, expression)));
        }
        return getPythonPool().withValue(expression, fn);
    }

    private static Value getOrCreateValue(Context context, String expression) {
        // no monitor around the eval, which would make every other caller wait for it, and no compute
        // function of the map, which a re-entrant eval would fail as a recursive update: the
        // concurrent map settles a duplicate evaluation instead
        PythonContextRegistry.ContextState state = PythonContextRegistry.state(context);
        String key = PythonContextRegistry.ContextState.VALUE_KEY_PREFIX + expression;
        Value value = state.helpers.get(key);
        if (value == null || PythonConversion.isNone(value)) {
            value = context.eval(PYTHON, expression);
            Value existing = state.helpers.putIfAbsent(key, value);
            if (existing != null && !PythonConversion.isNone(existing)) {
                value = existing;
            }
        }
        return value;
    }

    static boolean shouldOffloadPooledExecution() {
        if (!Thread.currentThread().isVirtual() || PythonContextRegistry.inExecutionFrame() || OFFLOADED.get() != null) {
            // a caller already running in a context is re-entrant: the call runs in that context, as
            // every entry point does next, and another thread would wait for the context it holds. A
            // worker the call was offloaded to runs it, though it is virtual too (a virtual I/O executor)
            return false;
        }
        BeanProvider<ExecutorService> provider = pooledExecutorServiceProvider();
        return provider != null
            && provider.isResolvable()
            && PythonAsyncioRuntime.currentEventLoopForContext() == null;
    }

    static <T> T offloadPooledExecution(Supplier<T> action) {
        BeanProvider<ExecutorService> provider = pooledExecutorServiceProvider();
        if (provider == null || !provider.isResolvable()) {
            return action.get();
        }
        try {
            return provider.get().submit(() -> {
                OFFLOADED.set(Boolean.TRUE);
                try {
                    return action.get();
                } finally {
                    OFFLOADED.remove();
                }
            }).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while offloading pooled Python execution", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Pooled Python execution failed", cause);
        }
    }

    /**
     * Inject an attribute into all pooled script contexts.
     *
     * @param packageName The package
     * @param scriptName The script name
     * @param attribute The attribute name
     * @param value The value to inject
     */
    @UsedByGeneratedCode
    public static void injectPooledScript(String packageName, String scriptName, String attribute, Object value) {
        if (usePrimaryContext()) {
            // guest work on the shared primary context: framed, so a close waits for it
            withPrimaryContext(context -> {
                Value script = findScript(packageName, scriptName, context);
                script.putMember(attribute, PythonCoercion.coerceToContext(value, context));
                return null;
            });
            return;
        }
        getPythonPool().injectScript(packageName, scriptName, attribute, value);
    }

    /**
     * Inject an async-adapted attribute into all pooled script contexts.
     *
     * @param packageName The package
     * @param scriptName The script name
     * @param attribute The attribute name
     * @param value The value to inject
     */
    @UsedByGeneratedCode
    public static void injectPooledScriptAsync(String packageName, String scriptName, String attribute, Object value) {
        if (usePrimaryContext()) {
            withPrimaryContext(context -> {
                Value script = findScript(packageName, scriptName, context);
                script.putMember(attribute, PythonCoercion.asyncMemberValue(script, value));
                return null;
            });
            return;
        }
        getPythonPool().injectScriptAsync(packageName, scriptName, attribute, value);
    }

    /**
     * Invoke a method on a pooled class instance.
     *
     * @param classReference The Python class reference
     * @param methodName The method name
     * @param args Arguments
     * @return The polyglot result
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value invokePooled(PythonClassReference classReference, String methodName, Object... args) {
        return withPooled(classReference, v -> PythonInvocation.invokePooledMethod(v, methodName, args));
    }

    /**
     * Invoke an async method on a pooled class instance and drive the coroutine while the borrowed
     * context is still leased to the call; the context is returned to the pool once the stage completes.
     *
     * @param classReference The Python class reference
     * @param methodName The method name
     * @param args Arguments
     * @return The stage of the coroutine
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static CompletionStage<?> invokePooledAsync(PythonClassReference classReference, String methodName, Object... args) {
        return withPooledStage(classReference, v -> PythonAsyncioRuntime.toCompletionStage(
            PythonInvocation.invokePooledMethod(v, methodName, args)
        ));
    }

    /**
     * Invoke an async method on a pooled script and drive the coroutine while the borrowed context
     * is still leased to the call; the context is returned to the pool once the stage completes.
     *
     * @param packageName The package
     * @param scriptName The script name
     * @param methodName The method name
     * @param args Arguments
     * @return The stage of the coroutine
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static CompletionStage<?> invokePooledScriptAsync(String packageName, String scriptName, String methodName, Object... args) {
        return withPooledScriptStage(packageName, scriptName, v -> PythonAsyncioRuntime.toCompletionStage(
            PythonInvocation.executePooledFunction(v, methodName, args)
        ));
    }

    /**
     * Invoke an async generator method on a pooled class instance and expose the generator as a
     * publisher. On a Netty event loop the generator runs in the loop's own context, which needs no
     * lease; without a loop the call fails, since nothing could drive the generator after the borrowed
     * context is returned to the pool.
     *
     * @param classReference The Python class reference
     * @param methodName The method name
     * @param args Arguments
     * @return The publisher of the generator's elements
     * @since 5.2.3
     */
    @UsedByGeneratedCode
    public static Publisher<?> invokePooledPublisher(PythonClassReference classReference, String methodName, Object... args) {
        return withPooled(classReference, v -> PythonAsyncioRuntime.generatorToPublisher(
            PythonInvocation.invokePooledMethod(v, methodName, args)
        ));
    }

    /**
     * Invoke an async generator function of a pooled script and expose the generator as a publisher;
     * see {@link #invokePooledPublisher(PythonClassReference, String, Object...)}.
     *
     * @param packageName The package
     * @param scriptName The script name
     * @param methodName The function name
     * @param args Arguments
     * @return The publisher of the generator's elements
     * @since 5.2.3
     */
    @UsedByGeneratedCode
    public static Publisher<?> invokePooledScriptPublisher(String packageName, String scriptName, String methodName, Object... args) {
        return withPooledScript(packageName, scriptName, v -> PythonAsyncioRuntime.generatorToPublisher(
            PythonInvocation.executePooledFunction(v, methodName, args)
        ));
    }

    private static CompletionStage<?> withPooledStage(PythonClassReference classReference, Function<Value, CompletionStage<?>> fn) {
        if (shouldOffloadPooledExecution()) {
            return offloadPooledExecution(() -> withPooledStage(classReference, fn));
        }
        if (usePrimaryContext()
            || PythonContextRegistry.inExecutionFrame()
            || PythonAsyncioRuntime.currentEventLoopForContext() != null) {
            // no lease to keep: the primary context, the context of the caller's frame or the loop's own
            // context, where the coroutine continues; withPooled runs the call as for any other result
            return withPooled(classReference, fn);
        }
        return getPythonPool().withClassUntilComplete(classReference, fn);
    }

    private static CompletionStage<?> withPooledScriptStage(String packageName, String scriptName, Function<Value, CompletionStage<?>> fn) {
        if (shouldOffloadPooledExecution()) {
            return offloadPooledExecution(() -> withPooledScriptStage(packageName, scriptName, fn));
        }
        if (usePrimaryContext()) {
            return withPrimaryContext(context -> fn.apply(findScript(packageName, scriptName, context)));
        }
        Context entered = enteredContext();
        if (entered != null) {
            return fn.apply(getPythonPool().getScript(entered, packageName, scriptName));
        }
        PythonEventLoop eventLoop = PythonAsyncioRuntime.currentEventLoopForContext();
        if (eventLoop != null) {
            PythonPool pool = getPythonPool();
            Context context = pool.getEventLoopContext(eventLoop);
            return PythonContextRegistry.withTrackedExecutionFrame(context, () -> fn.apply(pool.getEventLoopScript(eventLoop, packageName, scriptName)));
        }
        return getPythonPool().withScriptUntilComplete(packageName, scriptName, fn);
    }




    /**
     * Invoke a method on a pooled script instance.
     *
     * @param packageName The package
     * @param scriptName The script name
     * @param methodName The method name
     * @param args Arguments
     * @return The polyglot result
     */
    /**
     * An attribute of a pooled module: the bean injected for a parameter of a module function
     * ({@code ctx: ApplicationContext = Inject()}), which the generated bridge passes to the function.
     *
     * @param packageName The package name
     * @param scriptName  The module name
     * @param name        The attribute name
     * @return The attribute value
     * @since 5.3.0
     */
    @UsedByGeneratedCode
    public static Value pooledScriptAttribute(String packageName, String scriptName, String name) {
        return withPooledScript(packageName, scriptName, module -> module.getMember(name));
    }

    @UsedByGeneratedCode
    public static Value invokePooledScript(String packageName, String scriptName, String methodName, Object... args) {
        return withPooledScript(packageName, scriptName, v -> PythonInvocation.executePooledFunction(v, methodName, args));
    }

    /**
     * Create an instance that is abstract and fill out the abstract methods with stubs to be later populated.
     *
     * @param classReference The Python class reference
     * @param args The args
     * @return The new instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newIntroduction(PythonClassReference classReference, Object... args) {
        return newIntroduction(getContext(), classReference, args);
    }

    /**
     * Create an abstract introduction instance in a supplied context.
     *
     * @param context The target context
     * @param classReference The Python class reference
     * @param args The args
     * @return The new instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newIntroduction(Context context, PythonClassReference classReference, Object... args) {
        // generated code reaches this outside any bridge call: the work is an execution of the context
        return PythonContextRegistry.withExecutionFrame(context, () -> {
            Value pythonClass = findClass(classReference, context);
            prepareIntroductionClass(classReference, pythonClass);
            return instantiate(classReference, args, pythonClass);
        });
    }

    /**
     * Prepare an introduction class once per context, within its execution frame.
     *
     * @param classReference The stable class reference
     * @param pythonClass The resolved class in the executing context
     */
    @Internal
    public static void prepareIntroductionClass(PythonClassReference classReference, Value pythonClass) {
        Context context = pythonClass.getContext();
        PythonContextRegistry.ContextState state = PythonContextRegistry.state(context);
        String key = classReference.cacheKey();
        if (!state.preparedIntroductionClasses.contains(key)) {
            // As in helper(), execute Python outside map monitors. The guest helper is idempotent.
            helper(context, PREPARE_INTRODUCTION).executeVoid(pythonClass);
            // A failed preparation must remain retryable.
            state.preparedIntroductionClasses.add(key);
        }
    }

    /**
     * Create a new abstract introduction instance, omitting trailing null arguments that correspond
     * to Python constructor defaults.
     *
     * @param classReference The Python class reference
     * @param requiredArgCount The number of non-defaulted positional constructor arguments
     * @param args The arguments
     * @return The new instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newIntroductionWithDefaultedTrailingNulls(PythonClassReference classReference,
                                                                  int requiredArgCount,
                                                                  Object... args) {
        return newIntroduction(classReference, trimDefaultedTrailingNulls(requiredArgCount, args));
    }

    /**
     * Create an abstract introduction instance in a supplied context, omitting trailing defaults.
     *
     * @param context The target context
     * @param classReference The Python class reference
     * @param requiredArgCount The number of non-defaulted positional constructor arguments
     * @param args The arguments
     * @return The new instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newIntroductionWithDefaultedTrailingNulls(Context context,
                                                                  PythonClassReference classReference,
                                                                  int requiredArgCount,
                                                                  Object... args) {
        return newIntroduction(context, classReference, trimDefaultedTrailingNulls(requiredArgCount, args));
    }

    /**
     * Create a new instance for the given class reference and args.
     *
     * @param classReference The Python class reference
     * @param args The args
     * @return The new instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newInstance(PythonClassReference classReference, Object... args) {
        return newInstance(getContext(), classReference, args);
    }

    /**
     * Create a new instance in a supplied context.
     *
     * @param context The target context
     * @param classReference The Python class reference
     * @param args The args
     * @return The new instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newInstance(Context context, PythonClassReference classReference, Object... args) {
        return PythonContextRegistry.withExecutionFrame(context, () -> {
            Value pythonClass = findClass(classReference, context);
            return instantiate(classReference, constructorArguments(context, classReference, pythonClass, args), pythonClass);
        });
    }

    /**
     * Resolve a Python enum constant by its Java enum name.
     *
     * @param classReference The Python class reference
     * @param name The enum constant name
     * @return The Python enum constant
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value enumValue(PythonClassReference classReference, String name) {
        return enumValue(getContext(), classReference, name);
    }

    /**
     * Resolve a Python enum constant by its Java enum name in a supplied context.
     *
     * @param context The target context
     * @param classReference The Python class reference
     * @param name The enum constant name
     * @return The Python enum constant
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value enumValue(Context context, PythonClassReference classReference, String name) {
        return PythonContextRegistry.withExecutionFrame(context, () -> enumValueInFrame(context, classReference, name));
    }

    private static Value enumValueInFrame(Context context, PythonClassReference classReference, String name) {
        Value pythonClass = findClass(classReference, context);
        return withContextClassLoader(() -> {
            Value enumValue = pythonClass.getMember(name);
            if (enumValue != null && !PythonConversion.isNone(enumValue)) {
                return enumValue;
            }
            Value members = pythonClass.getMember("__members__");
            if (members != null && members.hasHashEntries()) {
                enumValue = members.getHashValue(name);
                if (enumValue != null && !PythonConversion.isNone(enumValue)) {
                    return enumValue;
                }
            }
            String qualifiedName = qualifiedName(classReference);
            throw new IllegalArgumentException("Cannot resolve Python enum constant: " + qualifiedName + "." + name);
        });
    }

    /**
     * Create a new instance, omitting trailing null arguments that correspond to Python constructor
     * defaults.
     *
     * @param classReference The Python class reference
     * @param requiredArgCount The number of non-defaulted positional constructor arguments
     * @param args The arguments
     * @return The new instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newInstanceWithDefaultedTrailingNulls(PythonClassReference classReference,
                                                             int requiredArgCount,
                                                             Object... args) {
        return newInstance(classReference, trimDefaultedTrailingNulls(requiredArgCount, args));
    }

    /**
     * Create a new instance in a supplied context, omitting trailing defaults.
     *
     * @param context The target context
     * @param classReference The Python class reference
     * @param requiredArgCount The number of non-defaulted positional constructor arguments
     * @param args The arguments
     * @return The new instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newInstanceWithDefaultedTrailingNulls(Context context,
                                                              PythonClassReference classReference,
                                                              int requiredArgCount,
                                                              Object... args) {
        return newInstance(context, classReference, trimDefaultedTrailingNulls(requiredArgCount, args));
    }

    /**
     * Create a new instance through the constructor of the Python class, leaving out every defaulted
     * argument that is {@code null}, wherever it is, so that Python applies its default. Every argument
     * is passed by name, so keyword-only parameters work too: a dataclass deserialized from a document
     * that omits a field gets the default the class declares for it, whatever its kind (an enum member,
     * a call, a {@code default_factory}), and its {@code __post_init__} runs.
     *
     * <p>A {@code null} argument means that there is no value: as a deserializer passes {@code null} both
     * for a property the document omits and for an explicit {@code null}, a defaulted argument that is
     * {@code null} gets the default, even where the default is not {@code None}. An empty
     * {@link Optional}, which a deserializer passes for an {@code Optional[T]} property that is omitted or
     * {@code null}, is no value either.</p>
     *
     * @param classReference The Python class reference
     * @param parameterNames The names of the constructor parameters, in the order of the arguments
     * @param defaulted Whether each constructor parameter declares a default, in the order of the arguments
     * @param args The arguments
     * @return The new instance
     * @since 5.2.27
     */
    @Internal
    @UsedByGeneratedCode
    public static Value newInstanceOmittingDefaultedNulls(PythonClassReference classReference,
                                                          String[] parameterNames,
                                                          boolean[] defaulted,
                                                          @Nullable Object... args) {
        Context context = getContext();
        @Nullable Object[] givenArgs = withoutEmptyDefaultedOptionals(defaulted, args);
        return PythonContextRegistry.withExecutionFrame(context, () -> {
            Value pythonClass = findClass(classReference, context);
            Object[] constructorArguments = PythonCoercion.coerceArgumentsToContext(
                context,
                constructorArguments(context, classReference, pythonClass, givenArgs)
            );
            return withContextClassLoader(() -> {
                Object[] helperArguments = new Object[constructorArguments.length + 3];
                helperArguments[0] = pythonClass;
                helperArguments[1] = parameterNames;
                helperArguments[2] = defaulted;
                System.arraycopy(constructorArguments, 0, helperArguments, 3, constructorArguments.length);
                return helper(context, NEW_INSTANCE_OMITTING_DEFAULTS).execute(helperArguments);
            });
        });
    }

    /**
     * The arguments with every empty {@link Optional} of a defaulted parameter replaced by {@code null}, so
     * that it gets the default of the class rather than overriding it.
     */
    private static @Nullable Object[] withoutEmptyDefaultedOptionals(boolean[] defaulted, @Nullable Object[] args) {
        @Nullable Object[] result = args;
        for (int i = 0; i < args.length && i < defaulted.length; i++) {
            if (defaulted[i] && args[i] instanceof Optional<?> optional && optional.isEmpty()) {
                if (result == args) {
                    result = args.clone();
                }
                result[i] = null;
            }
        }
        return result;
    }

    /**
     * Create a Python instance without invoking {@code __init__}.
     *
     * @param classReference The Python class reference
     * @return The new uninitialized instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newUninitializedInstance(PythonClassReference classReference) {
        return newUninitializedInstance(getContext(), classReference);
    }

    /**
     * Create an instance without invoking {@code __init__} in a supplied context.
     *
     * @param context The target context
     * @param classReference The Python class reference
     * @return The new uninitialized instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newUninitializedInstance(Context context, PythonClassReference classReference) {
        return PythonContextRegistry.withExecutionFrame(context,
            () -> uninitializedInstanceFactory(context, classReference).execute());
    }

    /**
     * Create an instance without invoking {@code __init__} and populate its properties in a supplied context.
     *
     * @param context The target context
     * @param classReference The Python class reference
     * @param props Map of property names to values
     * @return The populated uninitialized instance
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newUninitializedInstance(Context context,
                                                 PythonClassReference classReference,
                                                 @Nullable Map<String, Object> props) {
        // one frame from the class lookup to the last member write
        return PythonContextRegistry.withExecutionFrame(context, () -> {
            Value instance = newUninitializedInstance(context, classReference);
            populateProperties(instance, props);
            return instance;
        });
    }

    /**
     * Allocate an instance of a class as {@link #newInstance(PythonClassReference, Object...)} would,
     * through the {@code __new__} of the class with the constructor arguments, without running
     * {@code __init__}, which {@link #initializeInstance(AllocatedInstance)} runs next with the same
     * arguments. A Python class extending a Java class whose super constructor takes no argument is
     * created this way: the generated Java instance is constructed and bound to the Python object in
     * between, so that the inherited Java methods {@code __init__} calls run on it. A class whose
     * metaclass customizes {@code __call__} is created by calling it, as before.
     *
     * @param classReference The Python class reference
     * @param args The args
     * @return The allocated instance
     * @since 5.2.16
     */
    @UsedByGeneratedCode
    public static AllocatedInstance allocateInstance(PythonClassReference classReference, Object... args) {
        Context context = getContext();
        return PythonContextRegistry.withExecutionFrame(context, () -> {
            Value pythonClass = findClass(classReference, context);
            Object[] arguments = PythonCoercion.coerceArgumentsToContext(context, constructorArguments(context, classReference, pythonClass, args));
            Object[] helperArguments = new Object[arguments.length + 1];
            helperArguments[0] = pythonClass;
            System.arraycopy(arguments, 0, helperArguments, 1, arguments.length);
            Value allocation = withContextClassLoader(() -> helper(context, ALLOCATE_INSTANCE).execute(helperArguments));
            return new AllocatedInstance(allocation.getArrayElement(0), pythonClass, arguments, allocation.getArrayElement(1).asBoolean());
        });
    }

    /**
     * Allocate an instance of a class without {@code __init__}, omitting trailing null arguments that
     * correspond to Python constructor defaults.
     *
     * @param classReference The Python class reference
     * @param requiredArgCount The number of non-defaulted positional constructor arguments
     * @param args The arguments
     * @return The allocated instance
     * @since 5.2.16
     */
    @UsedByGeneratedCode
    public static AllocatedInstance allocateInstanceWithDefaultedTrailingNulls(PythonClassReference classReference,
                                                                               int requiredArgCount,
                                                                               Object... args) {
        return allocateInstance(classReference, trimDefaultedTrailingNulls(requiredArgCount, args));
    }

    /**
     * Run {@code __init__} on an instance {@link #allocateInstance} returned, with the arguments
     * {@code __new__} received, as a call of the class would: only when the instance is one of the
     * class and was not created by a customized metaclass {@code __call__} already.
     *
     * @param allocated The allocated instance
     * @since 5.2.16
     */
    @UsedByGeneratedCode
    public static void initializeInstance(AllocatedInstance allocated) {
        if (allocated.initialized) {
            return;
        }
        Context context = allocated.instance.getContext();
        PythonContextRegistry.withExecutionFrame(context, () -> {
            Object[] helperArguments = new Object[allocated.arguments.length + 2];
            helperArguments[0] = allocated.instance;
            helperArguments[1] = allocated.pythonClass;
            System.arraycopy(allocated.arguments, 0, helperArguments, 2, allocated.arguments.length);
            return withContextClassLoader(() -> helper(context, INITIALIZE_INSTANCE).execute(helperArguments));
        });
    }

    /**
     * Create a new instance and set properties via member assignment when no constructor exists.
     *
     * @param classReference The Python class reference
     * @param props Map of property names to values
     * @return The new instance with members populated
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newInstance(PythonClassReference classReference, @Nullable Map<String, Object> props) {
        return newInstance(getContext(), classReference, props);
    }

    /**
     * Create a new instance and populate its properties in a supplied context.
     *
     * @param context The target context
     * @param classReference The Python class reference
     * @param props Map of property names to values
     * @return The new instance with members populated
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newInstance(Context context, PythonClassReference classReference, @Nullable Map<String, Object> props) {
        return PythonContextRegistry.withExecutionFrame(context, () -> {
            Value pythonClass = findClass(classReference, context);
            return withContextClassLoader(() -> {
                Value instance = instantiate(classReference, new Object[0], pythonClass);
                populateProperties(instance, props);
                return instance;
            });
        });
    }

    /**
     * Create a new frozen dataclass instance and set properties without invoking __init__.
     *
     * @param classReference The Python class reference
     * @param props Map of property names to values
     * @return The new frozen dataclass instance with members populated
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newFrozenDataclassInstance(PythonClassReference classReference, @Nullable Map<String, Object> props) {
        return newFrozenDataclassInstance(getContext(), classReference, props);
    }

    /**
     * Create a frozen dataclass instance and populate its properties in a supplied context.
     *
     * @param context The target context
     * @param classReference The Python class reference
     * @param props Map of property names to values
     * @return The new instance with members populated
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value newFrozenDataclassInstance(Context context,
                                                   PythonClassReference classReference,
                                                   @Nullable Map<String, Object> props) {
        return PythonContextRegistry.withExecutionFrame(context, () -> withContextClassLoader(() -> {
            Value instance = uninitializedInstanceFactory(context, classReference).execute();
            populateProperties(instance, props);
            return instance;
        }));
    }

    private static void populateProperties(Value instance, @Nullable Map<String, Object> props) {
        if (props != null && !props.isEmpty()) {
            Value propertySetter = propertySetter(instance.getContext());
            for (java.util.Map.Entry<String, Object> e : props.entrySet()) {
                propertySetter.execute(instance, e.getKey(), attributeValue(e.getValue(), instance.getContext()));
            }
        }
    }

    /**
     * Set a property on an instance without invoking an overridden {@code __setattr__} implementation.
     *
     * @param instance The target instance
     * @param name The property name
     * @param value The property value
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static void setInstanceProperty(Value instance, String name, @Nullable Object value) {
        propertySetter(instance.getContext()).execute(instance, name, attributeValue(value, instance.getContext()));
    }

    /**
     * The value an attribute is set to for a Java value: a Java {@code null} is the {@link #none(Context) None}
     * of the context, as it is when a wrapper writes the attribute.
     */
    private static @Nullable Object attributeValue(@Nullable Object value, Context context) {
        return value == null ? none(context) : PythonCoercion.coerceToContext(value, context);
    }

    private static Value uninitializedInstanceFactory(Context context, PythonClassReference classReference) {
        PythonContextRegistry.ContextState state = PythonContextRegistry.state(context);
        String key = classReference.cacheKey();
        Value factory = state.uninitializedInstanceFactories.get(key);
        if (factory == null) {
            // Binding the class once lets subsequent allocations execute without arguments.
            // Passing a Python class to execute on every allocation makes GraalPy probe it for
            // special positional/keyword argument markers, raising internal AttributeErrors.
            // As in getOrCreateValue, bind outside the map's compute functions, which run no guest code.
            factory = helper(context, NEW_UNINITIALIZED_INSTANCE)
                .invokeMember("__get__", findClass(classReference, context));
            Value existing = state.uninitializedInstanceFactories.putIfAbsent(key, factory);
            if (existing != null) {
                factory = existing;
            }
        }
        return factory;
    }

    private static Value propertySetter(Context context) {
        return helper(context, SET_INSTANCE_PROPERTY);
    }

    /**
     * The helper that assigns several instance attributes in one guest call.
     *
     * @param context The context
     * @return The helper function
     */
    static Value propertiesSetter(Context context) {
        return helper(context, SET_INSTANCE_PROPERTIES);
    }

    private static Value instantiate(PythonClassReference classReference, Object[] args, Value pythonClass) {
        return withContextClassLoader(() -> {
            if (pythonClass.canInstantiate()) {
                return pythonClass.newInstance(PythonCoercion.coerceArgumentsToContext(pythonClass.getContext(), args));
            } else {
                throw new InstantiationException("Cannot instantiate class: " + qualifiedName(classReference) + ". Ensure the class is a valid Python class and is non-abstract.");
            }
        });
    }

    private static Object[] trimDefaultedTrailingNulls(int requiredArgCount, Object[] args) {
        int length = args.length;
        while (length > requiredArgCount && args[length - 1] == null) {
            length--;
        }
        return length == args.length ? args : Arrays.copyOf(args, length);
    }

    /**
     * Find a Python class by pre-split class reference.
     *
     * @param classReference The Python class reference
     * @return The class Value
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value findClass(PythonClassReference classReference) {
        // the primary context is shared: the import runs inside a frame of it
        return withPrimaryContext(context -> findClass(classReference, context));
    }

    /**
     * The object pooled calls use in a context the pool does not manage: the primary context when no
     * pool is registered or the context is reused, or a context the caller hands in. The pool creates
     * an instance of an instantiable class in each of its contexts and calls its methods on that
     * instance ({@code PythonPool.getOrCreateClass}); handing the class itself to those calls would
     * run every method without {@code self}. The instance is created once per context and
     * application, and cached in the context's state.
     *
     * @param classReference The class
     * @param context The context that owns the instance
     * @return An instance of the class, or the class itself when it cannot be instantiated
     */
    static Value pooledClassInstance(PythonClassReference classReference, Context context) {
        return pooledClassInstance(classReference, context, () -> {
            Value pythonClass = findClass(classReference, context);
            return pythonClass.canInstantiate() ? pythonClass.newInstance() : pythonClass;
        });
    }

    /**
     * {@link #pooledClassInstance(PythonClassReference, Context)} with the construction given.
     *
     * @param classReference The class
     * @param context The context that owns the instance
     * @param construction Constructs the instance
     * @return The instance
     */
    @SuppressWarnings("java:S1181") // an Error is handed to the waiting callers and rethrown, not handled
    static Value pooledClassInstance(PythonClassReference classReference, Context context, Supplier<Value> construction) {
        // the instances of the application now using the context, pending and constructed alike: a reused
        // context swaps the whole map when the application ends, so a constructor still running then
        // publishes only into the map of its own application
        Map<String, SharedInstance> instances = PythonContextRegistry.state(context).pooledInstances;
        String key = classCacheKey(classReference);
        SharedInstance existing = instances.get(key);
        if (existing != null) {
            return existing.await(classReference);
        }
        // the context may be shared (the primary one): one caller constructs, the others wait for it, so
        // __init__ runs once. Not under a lock or in a compute function: callers would wait on guest code
        // they cannot see, and a constructor resolving its own class would fail as a recursive update
        SharedInstance mine = new SharedInstance(Thread.currentThread());
        existing = instances.putIfAbsent(key, mine);
        if (existing != null) {
            return existing.await(classReference);
        }
        try {
            Value created = construction.get();
            mine.complete(created);
            return created;
        } catch (RuntimeException | Error e) {
            // the failed construction is not cached: removed before the waiters wake, so one that tries
            // again constructs again. The waiters hold it and get the constructor's own failure, an Error
            // too, and it is rethrown unchanged
            instances.remove(key, mine);
            mine.fail(e);
            throw e;
        } finally {
            if (!mine.instance.isDone()) {
                // a checked exception thrown undeclared: the waiters must not wait forever
                instances.remove(key, mine);
                mine.fail(new IllegalStateException("The construction of the pooled Python class ["
                    + classReference.displayName() + "] failed"));
            }
        }
    }

    /**
     * Forgets the instances {@link #pooledClassInstance} created in a context that outlives its
     * application (a reused context): they are beans of that application, and the next one creates its own.
     * Constructions still pending complete in the forgotten map, which the next application never reads.
     *
     * @param context The context
     */
    static void forgetPooledClassInstances(Context context) {
        PythonContextRegistry.ContextState state = PythonContextRegistry.existingState(context);
        if (state != null) {
            state.pooledInstances = new ConcurrentHashMap<>();
        }
    }

    /**
     * The class in a given context, rather than in the current one.
     *
     * @param classReference The class
     * @param ctx The context to resolve it in
     * @return The class Value, belonging to that context
     * @since 5.2.10
     */
    public static Value findClass(PythonClassReference classReference, Context ctx) {
        // Resolving a class means importing its module and asking inspect.isclass, several guest
        // calls that dominated the cost of rebuilding a dataclass in a pooled context. Classes are
        // therefore cached per context; the cache lives and dies with the context state.
        PythonContextRegistry.ContextState state = PythonContextRegistry.state(ctx);
        String cacheKey = classCacheKey(classReference);
        Value cached = state.classes.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        Value resolved = resolveClass(classReference, ctx);
        state.classes.put(cacheKey, resolved);
        return resolved;
    }

    /**
     * The key of a class in the per-context class cache.
     *
     * @param classReference The class reference
     * @return The cache key
     */
    static String classCacheKey(PythonClassReference classReference) {
        String[] nested = classReference.nestedMemberNames();
        if (nested.length == 0) {
            return qualifiedName(classReference) + '#' + classReference.rootName();
        }
        return qualifiedName(classReference) + '#' + classReference.rootName() + '.' + String.join(".", nested);
    }

    private static Value resolveClass(PythonClassReference classReference, Context ctx) {
        if (classReference.packageName() == null || PYTHON.equals(classReference.packageName())) {
            Value value = ctx.getBindings(PYTHON).getMember(classReference.rootName());
            if (value == null) {
                Value member = PythonPackageImports.importModule(ctx, classReference.rootName()).getMember(classReference.rootName());
                if (member == null) {
                    throw new InstantiationException("Cannot find Python class: " + classReference.displayName());
                }
                value = member;
            }
            return nestedMember(value, classReference);
        }

        try {
            return nestedMember(PythonPackageImports.importPackageMember(ctx, classReference.packageName(), classReference.rootName()), classReference);
        } catch (Exception e) {
            throw new InstantiationException("Failed to import Python class [" + qualifiedName(classReference) + "]: " + e.getMessage(), e);
        }
    }

    private static Value nestedMember(Value root, PythonClassReference classReference) {
        Value value = root;
        for (String nestedName : classReference.nestedMemberNames()) {
            value = value.getMember(nestedName);
            if (value == null) {
                throw new InstantiationException("Cannot find Python class: " + classReference.displayName());
            }
        }
        return value;
    }

    private static String qualifiedName(PythonClassReference classReference) {
        return classReference.packageName() == null || PYTHON.equals(classReference.packageName())
            ? classReference.displayName()
            : classReference.packageName() + "." + classReference.displayName();
    }

    /**
     * Find a Python script/module Value.
     * @param packageName The package name (or python for top-level)
     * @param scriptName The script/module name
     * @return The module Value
     */
    @UsedByGeneratedCode
    public static Value findScript(String packageName, String scriptName) {
        // the primary context is shared: the import runs inside a frame of it
        return withPrimaryContext(context -> findScript(packageName, scriptName, context));
    }

    /**
     * Resolve a Python module from a specific context.
     * <p>
     * Pooled script caching depends on this method returning a module value owned by {@code ctx};
     * callers must not share the returned value with another GraalPy context.
     *
     * @param packageName The Python package, or {@code python} for top-level scripts
     * @param scriptName The script/module name
     * @param ctx The context that should perform imports
     * @return The resolved module value
     */
    static Value findScript(String packageName, String scriptName, Context ctx) {
        Value v = ctx.getBindings(PYTHON);
        if (v != null) {
            if (PYTHON.equals(packageName)) {
                if ("Unnamed".equals(scriptName)) {
                    return v;
                } else {
                    return PythonPackageImports.importModule(ctx, scriptName);
                }
            } else {
                return PythonPackageImports.importModule(ctx, packageName + "." + scriptName);
            }
        } else {
            throw new InstantiationException("Cannot find Python module: " + packageName);
        }
    }

    /**
     * An attribute of the module or class a generated class stands for, such as the bean injected for a parameter of a
     * module function ({@code ctx: ApplicationContext = Inject()}).
     *
     * @param classReference The class reference
     * @param name           The attribute name
     * @return The attribute value
     * @since 5.3.0
     */
    @UsedByGeneratedCode
    public static Value getStaticAttribute(PythonClassReference classReference, String name) {
        Context ctx = getContext();
        return PythonContextRegistry.withExecutionFrame(ctx, () -> findClass(classReference, ctx).getMember(name));
    }

    /**
     * Invoke a static method on the given Python class.
     *
     * @param classReference The Python class reference
     * @param methodName The method name
     * @param args The method arguments
     * @return The method result
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value invokeStaticMethod(PythonClassReference classReference, String methodName, Object... args) {
        Context ctx = getContext();
        return PythonContextRegistry.withExecutionFrame(ctx, () -> findClass(classReference, ctx)
            .invokeMember(methodName, PythonCoercion.coerceArgumentsToContext(ctx, args)));
    }

    /**
     * Run host-initiated Python code inside an execution frame of the context, so shutdown waits for
     * it and nested bridge calls share the frame.
     *
     * @param context The context the operation executes in
     * @param operation The operation
     * @param <T> The result type
     * @param <X> The checked exception type the operation may throw
     * @return The operation result
     * @throws X When the operation throws
     */
    @Internal
    public static <T, X extends Throwable> T withExecutionFrame(Context context, CallableOp<T, X> operation) throws X {
        return PythonContextRegistry.withExecutionFrame(context, operation);
    }

    /**
     * Run a callback inside an execution frame unless its context is closing or already closed, in
     * which case the callback is skipped; the decision and the execution count are one step.
     *
     * @param context The context of the callback
     * @param operation The callback
     * @return {@code false} when the callback was skipped
     */
    @Internal
    public static boolean tryWithExecutionFrame(Context context, Runnable operation) {
        return PythonContextRegistry.tryWithExecutionFrame(context, operation);
    }

    /**
     * Run an operation inside an execution frame of a context that must still be tracked and not
     * closing: unlike {@link #withExecutionFrame} this never creates the state of an unknown (closed)
     * context. Used for callbacks on channels that outlive a Python context.
     *
     * @param context The context
     * @param operation The operation
     * @param <T> The result type
     * @param <X> The exception type
     * @return The result
     * @throws X When the operation throws
     * @throws IllegalStateException When the context is closing or closed
     */
    @Internal
    public static <T, X extends Throwable> T withTrackedExecutionFrame(Context context, CallableOp<T, X> operation) throws X {
        return PythonContextRegistry.withTrackedExecutionFrame(context, operation);
    }

    /**
     * A function of the {@code micronaut_runtime} module, resolved once per context.
     * <p>
     * Helpers are stored per context because Graal values cannot be shared across contexts. Their
     * initialization takes no Java monitor, which would make every caller wait for the import of the
     * module. Concurrent first calls are safe without one, because the module import is serialised by
     * the Python import lock and the caches are atomic. By default a thread waiting for a monitor in
     * a host call does not hold the GIL, so a monitor would only serialise callers that need not wait;
     * Python code that keeps the GIL during host calls ({@code polyglot.gil_locked_during_interop})
     * would deadlock against it, which is one more reason to take none.
     *
     * @param context The context
     * @param name The function name
     * @return The function
     */
    @Internal
    public static Value helper(Context context, String name) {
        PythonContextRegistry.ContextState state = PythonContextRegistry.state(context);
        Value helper = state.helpers.get(name);
        if (helper != null) {
            return helper;
        }
        if (HOT_PATCH_HELPER.equals(name)) {
            installRuntimeModuleFinder(context, HOT_PATCH_MODULE_NAME, HOT_PATCH_MODULE_RESOURCE, HOT_PATCH_MODULE_FALLBACK_SOURCE);
        }
        helper = runtimeModule(context, state).getMember(name);
        if (helper == null) {
            throw new IllegalStateException("The micronaut_runtime module does not define [" + name + "]");
        }
        Value existing = state.helpers.putIfAbsent(name, helper);
        return existing == null ? helper : existing;
    }

    /**
     * Resolve a helper installed by an explicit source, for bootstrap code that runs before the
     * runtime module can be imported.
     *
     * @param context The context that owns the helper function
     * @param name The binding name exposed by the helper source
     * @param source The source that installs the helper when absent
     * @return The helper function value for the context
     */
    static Value helper(Context context, String name, Source source) {
        PythonContextRegistry.ContextState state = PythonContextRegistry.state(context);
        Value helper = state.helpers.get(name);
        if (helper != null) {
            return helper;
        }
        Value bindings = context.getBindings(PYTHON);
        helper = bindings.getMember(name);
        if (helper == null || PythonConversion.isNone(helper)) {
            // two threads may install the same bootstrap helper at once: the source only defines
            // functions, so evaluating it twice binds equivalent functions and the cache keeps one
            context.eval(source);
            helper = bindings.getMember(name);
        }
        Value existing = state.helpers.putIfAbsent(name, helper);
        return existing == null ? helper : existing;
    }

    private static Value runtimeModule(Context context, PythonContextRegistry.ContextState state) {
        Value module = state.runtimeModule.get();
        if (module != null) {
            return module;
        }
        try {
            module = context.eval(IMPORT_RUNTIME_MODULE_SOURCE);
        } catch (PolyglotException e) {
            if (!isModuleNotFound(e)) {
                throw e;
            }
            // The virtual file system of this context does not carry the module (a bare context created
            // outside the application, or an application whose file system lists another module set):
            // serve it, and the Java imports module it imports, from the classpath resources and import
            // it again. The import system serialises the concurrent first imports of a module, so every
            // thread sees it complete.
            installJavaImportFinder(context);
            installRuntimeModuleFinder(context, RUNTIME_MODULE_NAME, RUNTIME_MODULE_RESOURCE, RUNTIME_MODULE_FALLBACK_SOURCE);
            module = context.eval(IMPORT_RUNTIME_MODULE_SOURCE);
        }
        Value existing = state.runtimeModule.compareAndExchange(null, module);
        return existing == null ? module : existing;
    }

    /**
     * Whether a failed import reports a missing module ({@code ModuleNotFoundError}), the case the
     * classpath fallback of a runtime module serves; any other failure is a real one.
     *
     * @param e The exception of the failed import
     * @return True if the module was not found
     */
    /**
     * Installs the meta path finder serving the Java packages, types and annotations the compiled
     * Python sources import, which the {@code micronaut_java_imports} module installs when it is
     * imported: importing it here makes sure the finder is in place before the application modules
     * import. The module is small and does not import the runtime module, whose import stays deferred
     * to the first bridge call.
     *
     * <p>The module the compiled sources bind the names of {@code pyronaut.build} to is served from the
     * classpath too, where the virtual file system of the context does not carry it: an application module
     * imports it, as does unpickling a build call in a context that has run no application module yet. The
     * finder comes after the path finder, so the copy of the virtual file system wins where there is one; the
     * module itself is imported by its first user.</p>
     *
     * @param context The context
     */
    static void installJavaImportFinder(Context context) {
        installRuntimeModuleFinder(context, PYRONAUT_BUILD_MODULE_NAME, PYRONAUT_BUILD_MODULE_RESOURCE, PYRONAUT_BUILD_MODULE_FALLBACK_SOURCE);
        try {
            context.eval(IMPORT_JAVA_IMPORTS_MODULE_SOURCE);
        } catch (PolyglotException e) {
            if (!isModuleNotFound(e)) {
                throw e;
            }
            // served from the class path resource like the runtime module (see runtimeModule)
            installRuntimeModuleFinder(context, JAVA_IMPORTS_MODULE_NAME, JAVA_IMPORTS_MODULE_RESOURCE, JAVA_IMPORTS_MODULE_FALLBACK_SOURCE);
            context.eval(IMPORT_JAVA_IMPORTS_MODULE_SOURCE);
        }
    }

    static boolean isModuleNotFound(PolyglotException e) {
        String message = e.getMessage();
        return message != null && message.contains("ModuleNotFoundError");
    }

    /**
     * Make a runtime module importable in a context whose virtual file system does not carry it, by
     * serving its classpath source through a meta path finder of the context. Installing is
     * idempotent and cheap once the finder exists; the source is read once per class loader.
     *
     * @param context The context
     * @param moduleName The module name
     * @param resource The classpath resource that holds the module source
     * @param cache The cache of the module source
     */
    static void installRuntimeModuleFinder(Context context, String moduleName, String resource, AtomicReference<@Nullable String> cache) {
        String source = cache.get();
        if (source == null) {
            try (InputStream inputStream = PythonContextRuntime.class.getClassLoader().getResourceAsStream(resource)) {
                if (inputStream == null) {
                    throw new IllegalStateException("Resource [" + resource + "] not found");
                }
                source = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException ioException) {
                throw new IllegalStateException("Unable to read [" + resource + "]", ioException);
            }
            String cached = cache.compareAndExchange(null, source);
            if (cached != null) {
                source = cached;
            }
        }
        helper(context, INSTALL_RUNTIME_MODULE_FINDER, INSTALL_RUNTIME_MODULE_FINDER_SOURCE).executeVoid(moduleName, source);
    }

    /**
     * {@link #withPrimaryContext(Function)} for a callback whose result is never {@code null}.
     *
     * @param callback The callback that receives the primary context
     * @param <T> The callback result type
     * @return The callback result
     */
    private static <T> T withPrimaryContextValue(Function<Context, T> callback) {
        Context primary = getContext();
        return PythonContextRegistry.withExecutionFrame(primary, () -> callback.apply(primary));
    }

    static <T extends @Nullable Object> T withPrimaryContext(Function<Context, T> callback) {
        Context primary = getContext();
        return PythonContextRegistry.withExecutionFrame(primary, () -> callback.apply(primary));
    }

    /**
     * Pre-split Python class identity used by generated bridge code.
     *
     * @param packageName The Python package, or {@code null} for top-level classes
     * @param rootName The top-level Python import/member name
     * @param nestedMemberNames The nested member names below the root class
     * @param displayName The class display name used in diagnostics
     * @param cacheKey The stable class cache key used by pooled contexts
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public record PythonClassReference(
        @Nullable String packageName,
        String rootName,
        String[] nestedMemberNames,
        String displayName,
        String cacheKey
    ) {
        /**
         * Create a Python class reference.
         *
         * @param packageName The Python package
         * @param rootName The top-level Python import/member name
         * @param nestedMemberNames The nested member names below the root class
         * @param displayName The class display name used in diagnostics
         * @param cacheKey The stable class cache key used by pooled contexts
         */
        public PythonClassReference {
            nestedMemberNames = nestedMemberNames.clone();
        }

        @Override
        public String[] nestedMemberNames() {
            return nestedMemberNames.clone();
        }

        // the generated members of a record compare an array by identity, which would make two references to
        // the same class unequal: the nested member names are compared, hashed and printed by their content
        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof PythonClassReference other)) {
                return false;
            }
            return Objects.equals(packageName, other.packageName)
                && Objects.equals(rootName, other.rootName)
                && Arrays.equals(nestedMemberNames, other.nestedMemberNames)
                && Objects.equals(displayName, other.displayName)
                && Objects.equals(cacheKey, other.cacheKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(packageName, rootName, Arrays.hashCode(nestedMemberNames), displayName, cacheKey);
        }

        @Override
        public String toString() {
            return "PythonClassReference[packageName=" + packageName
                + ", rootName=" + rootName
                + ", nestedMemberNames=" + Arrays.toString(nestedMemberNames)
                + ", displayName=" + displayName
                + ", cacheKey=" + cacheKey
                + ']';
        }
    }

    /**
     * An instance allocated by {@link #allocateInstance}, with the arguments its {@code __init__}
     * receives from {@link #initializeInstance(AllocatedInstance)}.
     *
     * @since 5.2.16
     */
    public static final class AllocatedInstance {
        private final Value instance;
        private final Value pythonClass;
        private final Object[] arguments;
        private final boolean initialized;

        private AllocatedInstance(Value instance, Value pythonClass, Object[] arguments, boolean initialized) {
            this.instance = instance;
            this.pythonClass = pythonClass;
            this.arguments = arguments;
            this.initialized = initialized;
        }

        /**
         * @return The instance, not initialized yet
         */
        @UsedByGeneratedCode
        public Value instance() {
            return instance;
        }
    }

    /**
     * An instance for {@link #pooledClassInstance}: constructed, or being constructed while other callers wait for it.
     */
    static final class SharedInstance {

        /** The construction each waiting thread waits for, to find constructors that wait for each other. */
        private static final Map<Thread, SharedInstance> WAITING = new ConcurrentHashMap<>();

        /** Completes with the instance, or with the failure of its construction. */
        final CompletableFuture<Value> instance = new CompletableFuture<>();
        /** The thread constructing the instance, until the construction completes. */
        private final AtomicReference<@Nullable Thread> constructor;

        SharedInstance(Thread constructor) {
            this.constructor = new AtomicReference<>(constructor);
        }

        void complete(Value value) {
            instance.complete(value);
            constructor.set(null);
        }

        void fail(Throwable failure) {
            instance.completeExceptionally(failure);
            constructor.set(null);
        }

        Value await(PythonClassReference classReference) {
            if (instance.isDone()) {
                return join();
            }
            Thread current = Thread.currentThread();
            if (constructor.get() == current) {
                throw new IllegalStateException("The constructor of the pooled Python class [" + classReference.displayName()
                    + "] needs an instance of the class itself");
            }
            // recorded before the check: of two constructors that start waiting for each other at once, the
            // later one to record its wait sees the other's
            WAITING.put(current, this);
            try {
                if (waitsFor(current)) {
                    throw new IllegalStateException("The constructors of pooled Python classes need instances of each other: "
                        + "the construction of [" + classReference.displayName() + "] waits for one that waits for this thread");
                }
                // a host wait: the thread holds no GIL, so the constructing thread runs __init__ meanwhile
                return join();
            } finally {
                WAITING.remove(current);
            }
        }

        /**
         * Whether this construction waits, through the constructions its constructor and theirs wait
         * for, for a thread.
         *
         * @param thread The thread
         * @return {@code true} when waiting for this construction would wait for the thread itself
         */
        private boolean waitsFor(Thread thread) {
            @Nullable SharedInstance next = this;
            // a chain longer than the waiting threads repeats without reaching this thread
            for (int i = 0; next != null && i <= WAITING.size(); i++) {
                Thread waitedFor = next.constructor.get();
                if (waitedFor == null) {
                    return false;
                }
                if (waitedFor == thread) {
                    return true;
                }
                next = WAITING.get(waitedFor);
            }
            return false;
        }

        private Value join() {
            try {
                return instance.join();
            } catch (CompletionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw e;
            }
        }
    }
}
