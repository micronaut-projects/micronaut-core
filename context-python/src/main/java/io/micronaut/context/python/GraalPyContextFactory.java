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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.event.BeanDestroyedEvent;
import io.micronaut.context.event.BeanDestroyedEventListener;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.order.Ordered;
import io.micronaut.runtime.exceptions.ApplicationStartupException;
import io.micronaut.runtime.graceful.GracefulShutdownCapable;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.executor.ExecutorConfiguration;
import io.micronaut.scheduling.executor.ExecutorType;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.graalvm.python.embedding.GraalPyResources;
import org.graalvm.python.embedding.VirtualFileSystem;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;

/**
 * Factory bean that creates and initializes the GraalPy context.
 * Loads the generated Python application script and makes the context
 * available via PythonContextRuntime for bridge classes to use.
 *
 * @author Micronaut Team
 * @since 5.2.0
 */
@Factory
@Experimental
public class GraalPyContextFactory implements BeanDestroyedEventListener<org.graalvm.polyglot.Context>, GracefulShutdownCapable, Ordered {
    public static final String APPLICATION_PATH = "META-INF/GRAALPY-VFS/micronaut-application";
    public static final String APPLICATION_SRC_PATH = APPLICATION_PATH + "/src/";
    public static final String INTERNAL_MAIN = "__main__.py";
    public static final String APPLICATION_MAIN = "main.py";
    public static final String PYRONAUT_MAIN_CLASS = "pyronaut_application.PyronautMain";
    /** Enables the per-context Python builtin used by context-reuse tests. */
    public static final String CONTEXT_ID_PROPERTY = "micronaut.python.context-id.enabled";
    private static final Logger LOG = LoggerFactory.getLogger(GraalPyContextFactory.class);
    /** The property that makes the {@code io} executor use virtual threads, which Python code cannot run on. */
    private static final String IO_VIRTUAL_PROPERTY = ExecutorConfiguration.PREFIX_IO + ".virtual";
    /** How long the startup check waits for a task on the {@code io} executor. */
    private static final long IO_EXECUTOR_PROBE_SECONDS = 10;
    private static final Source LOAD_VFS_MODULE_SOURCE = Source.newBuilder(PYTHON, """
        import importlib.util as __micronaut_importlib_util
        import sys as __micronaut_sys
        import types as __micronaut_types

        def __micronaut_load_vfs_module(module_path, loader_type=None):
            module = __micronaut_sys.modules.get('__main__')
            if module is None:
                module = __micronaut_types.ModuleType('__main__')
                __micronaut_sys.modules['__main__'] = module
            loader = None if loader_type is None else loader_type('__main__', module_path)
            spec = __micronaut_importlib_util.spec_from_file_location('__main__', module_path, loader=loader)
            module.__file__ = spec.origin
            spec.loader.exec_module(module)
        """, "micronaut-load-vfs-module.py").cached(true).buildLiteral();
    /**
     * Registers the interop types of the Java imports manifests in a context whose bootstrap made no Java import
     * (see {@code micronaut_java_imports}).
     */
    private static final Source REGISTER_INTEROP_TYPES_SOURCE = Source.newBuilder(PYTHON,
        "__import__('micronaut_java_imports').__micronaut_register_interop_types()", "micronaut-register-interop-types.py")
        .cached(true).buildLiteral();
    /**
     * Python code that completes the members of every Java object with what GraalPy host interop does not
     * resolve: the trailing-underscore aliases of members named after a Python keyword
     * ({@code builder.from_(...)} for {@code Builder.from(...)}, {@code spec.and_(other)} for
     * {@code Specification.and(other)}), the public methods a class inherits from a non-public
     * superclass (see {@link PythonHostMembers}), and the snake_case methods and read-only getter
     * properties the compiler computed for the Java types the sources reference
     * ({@code request.basic_auth(...)}, {@code server.port}).
     * <p>
     * The compiler rewrites keyword aliases only on names it can resolve statically (imported Java
     * classes and {@code java.type(...)} aliases). Objects that Java returns at runtime are plain GraalPy
     * foreign objects, so the alias is resolved here instead: a Python class registered with
     * {@code polyglot.register_interop_type} for {@code java.lang.Object} enters the type of every host
     * object instance and its {@code __getattr__} runs only after the regular foreign member lookup has
     * failed, retrying with the underscore stripped (the rule the compiler applies, {@code keyword.iskeyword},
     * so the same spelling works everywhere), then asking the runtime for an inherited member, then for
     * the snake_case method or getter property the compiler recorded for the object's class or one of its
     * supertypes ({@link PythonJavaInstanceMembers}). The names are read once per class loader and shared
     * by all contexts, no Java member is inspected at run time, and a real member of the object always
     * comes first.
     * <p>
     * It makes every {@link Exception} an instance of the Python {@code Exception} class, so that
     * {@code except Exception} catches the exceptions of Java calls ({@link Error}s remain only a
     * {@code BaseException}, as GraalPy makes every foreign exception).
     * <p>
     * It also makes every {@link java.util.concurrent.CompletionStage} and Reactive Streams publisher
     * awaitable, whichever Java call returned it (see {@link PythonAsyncioRuntime#awaitJava}).
     */
    private static final Source JAVA_OBJECT_MEMBERS_SOURCE = Source.newBuilder(PYTHON, """
        def __micronaut_register_java_object_members(instance_members):
            import keyword
            import java
            from polyglot import register_interop_type

            class MicronautJavaObject:
                __slots__ = ()

                def __getattr__(self, name):
                    if name.endswith('_') and keyword.iskeyword(name[:-1]):
                        try:
                            return getattr(self, name[:-1])
                        except AttributeError:
                            pass  # report the spelling the caller used, not the stripped one
                    if not name.startswith('__'):
                        resolved = instance_members.lookupFallback(self, name)
                        if resolved is not None:
                            if isinstance(resolved, str):
                                target = resolved[2:]
                                return getattr(self, target)() if resolved[0] == 'P' else getattr(self, target)
                            return resolved
                    raise AttributeError(f"foreign object has no attribute '{name}'")

            register_interop_type(java.type('java.lang.Object'), MicronautJavaObject)

            # GraalPy makes every Java throwable a BaseException only: a java.lang.Exception thrown by a Java call
            # is also an Exception, so that `except Exception` catches it like any Python error, while a
            # java.lang.Error stays out of reach of `except Exception`, as KeyboardInterrupt and SystemExit do
            class MicronautJavaException(Exception):
                __slots__ = ()

            register_interop_type(java.type('java.lang.Exception'), MicronautJavaException)

            # a CompletionStage or Publisher any Java call returned (Mono.toFuture(), a static factory) is
            # awaitable like the value of an injected client
            asyncio_runtime = java.type('io.micronaut.context.python.PythonAsyncioRuntime')

            class MicronautJavaAwaitable:
                __slots__ = ()

                def __await__(self):
                    return asyncio_runtime.awaitJava(self).__await__()

            for awaitable_type in ('java.util.concurrent.CompletionStage', 'org.reactivestreams.Publisher'):
                try:
                    register_interop_type(java.type(awaitable_type), MicronautJavaAwaitable)
                except (KeyError, ImportError, TypeError):
                    pass  # absent, or excluded by graalpy.context.host-class-lookup

        # the value of the source: the function, no longer bound in __main__
        globals().pop('__micronaut_register_java_object_members')
        """, "micronaut-java-object-members.py").cached(true).buildLiteral();
    /**
     * Installs the Python view of the generated Java wrappers ({@link ValueCoercible}). A wrapper a
     * Java call returns to Python is a foreign object; GraalPy treats an instance of a registered
     * interop type as an instance of the registered Python class, so the view makes the wrapper
     * report the class of, compare equal to, hash like and print as the Python object it wraps,
     * while its attributes and methods remain those of the wrapper (which delegates to the object).
     * <p>
     * The view reads {@link ValueCoercible#PYTHON_OBJECT_MEMBER} rather than the public
     * {@code asPolyglotValue()}: a wrapper built by another application's context has no object of
     * this context, and the synthetic member answers with the one of the context the caller runs in
     * without changing what {@code asPolyglotValue()} hands to Python code that calls it itself.
     */
    private static final Source JAVA_WRAPPER_VIEW_SOURCE = Source.newBuilder(PYTHON, """
        def __micronaut_register_java_wrapper_view(wrapper_class):
            import polyglot

            def unwrap(value):
                return value.__micronaut_python_object__() if isinstance(value, JavaWrapperView) else value

            class JavaWrapperView:
                @property
                def __class__(self):
                    return type(self.__micronaut_python_object__())

                def __eq__(self, other):
                    return self.__micronaut_python_object__() == unwrap(other)

                def __ne__(self, other):
                    return self.__micronaut_python_object__() != unwrap(other)

                def __hash__(self):
                    return hash(self.__micronaut_python_object__())

                def __repr__(self):
                    return repr(self.__micronaut_python_object__())

                def __str__(self):
                    return str(self.__micronaut_python_object__())

                def with_traceback(self, tb):
                    return self.__micronaut_python_object__().with_traceback(tb)

                def add_note(self, note):
                    return self.__micronaut_python_object__().add_note(note)

                def __reduce__(self):
                    return self.__micronaut_python_object__().__reduce__()

            # The wrapper of a Python exception is a java.lang.Exception, which makes its type derive from
            # Exception (see the Java object members); the view comes first in that type, so the exception
            # state the BaseException descriptors would read from the wrapper is that of the wrapped exception
            def delegated(name):
                def get(self):
                    return getattr(self.__micronaut_python_object__(), name)

                def set(self, value):
                    setattr(self.__micronaut_python_object__(), name, value)

                return property(get, set)

            for name in ('args', '__cause__', '__context__', '__suppress_context__', '__traceback__'):
                setattr(JavaWrapperView, name, delegated(name))

            try:
                polyglot.register_interop_type(wrapper_class, JavaWrapperView)
            except KeyError:
                pass  # already registered in this context

            # A wrapper Python reaches by iterating or indexing a Java collection (a repository result), as the
            # content of a Java Optional (findById(...).orElse(None)), or as the result of a method of an AOP
            # bean (a repository's findByTitle(...)), is handed over as the Python object
            # it wraps, so that reading its attributes is plain Python attribute access rather than a call
            # through the proxy for every read
            import java
            host_members = java.type('io.micronaut.context.python.PythonHostMembers')
            collection_type = java.type('java.util.Collection')
            list_type = java.type('java.util.List')

            def handed_over(value):
                return host_members.pythonObject(value) if isinstance(value, JavaWrapperView) else value

            def handed_over_by_index(elements):
                # a list is iterated as Python iterates its own: by index, up to the size it has at each step,
                # so a loop sees the elements its body appends or stores ahead of it, and stops at a removal,
                # where a batch read up front would not
                index = 0
                while index < elements.size():
                    yield handed_over(elements.get(index))
                    index += 1

            def lazily_handed_over(iterable):
                iterator = iterable.iterator()
                while iterator.hasNext():
                    yield handed_over(iterator.next())

            def handed_over_in_batches(collection):
                # one Java call hands over a batch of elements as a Python list; the batches grow, so a small
                # collection takes one call, and a loop that stops early on a large one converts few elements
                iterator = collection.iterator()
                size = 64
                while True:
                    batch = host_members.pythonElements(iterator, size)
                    yield from batch
                    if len(batch) < size:
                        return
                    size = min(size * 4, 4096)

            class UnwrappingJavaIterable:
                __slots__ = ()

                def __iter__(self):
                    # a list is read by index, as Python reads its own; any other collection holds its elements
                    # already and is handed over in batches, where a lazy iterable (a cursor, a generator) is
                    # handed over element by element
                    if isinstance(self, list_type):
                        return handed_over_by_index(self)
                    if isinstance(self, collection_type):
                        return handed_over_in_batches(self)
                    return lazily_handed_over(self)

            class UnwrappingJavaList:
                __slots__ = ()

                def __getitem__(self, index):
                    item = super().__getitem__(index)
                    if isinstance(index, slice):
                        return [handed_over(element) for element in item]
                    return handed_over(item)

            class HandingOverJavaOptional:
                __slots__ = ()

                def get(self):
                    return host_members.optionalElement(self)

                def orElse(self, other):
                    return host_members.optionalElementOrElse(self, other)

                def orElseGet(self, supplier):
                    return host_members.optionalElement(self) if self.isPresent() else supplier()

                def orElseThrow(self, *exception_supplier):
                    if exception_supplier and not self.isPresent():
                        raise exception_supplier[0]()
                    return host_members.optionalElement(self)

                def ifPresent(self, action):
                    if self.isPresent():
                        action(host_members.optionalElement(self))

                def ifPresentOrElse(self, action, empty_action):
                    if self.isPresent():
                        action(host_members.optionalElement(self))
                    else:
                        empty_action()

            # A wrapper a method of an introduction bean returns (a repository's save(...) or findByTitle(...), a
            # declarative client's call) is handed over too: the view wraps the bound Java methods of the bean.
            # It is not registered for other AOP beans (@Transactional services), whose attribute reads it would
            # all go through
            foreign_executable = type(host_members.pythonObject)

            def handing_over(method):
                def call(*arguments):
                    return handed_over(method(*arguments))
                return call

            class HandingOverIntroduced:
                __slots__ = ()

                def __getattribute__(self, name):
                    member = super().__getattribute__(name)
                    if type(member) is foreign_executable and not name.startswith('__'):
                        return handing_over(member)
                    return member

            for java_type, view in (('java.lang.Iterable', UnwrappingJavaIterable), ('java.util.List', UnwrappingJavaList),
                                    ('java.util.Optional', HandingOverJavaOptional),
                                    ('io.micronaut.aop.Introduced', HandingOverIntroduced)):
                try:
                    polyglot.register_interop_type(java.type(java_type), view)
                except KeyError:
                    pass  # already registered in this context
                except (ImportError, TypeError):
                    pass  # excluded by graalpy.context.host-class-lookup
        """, "micronaut-java-wrapper-view.py").cached(true).buildLiteral();

    private final ApplicationContext applicationContext;
    private boolean providedContext = false;
    /** The runtime installed for the context this factory built; {@code null} for a provided (reused) context. */
    private final AtomicReference<@Nullable PythonApplicationRuntime> runtime = new AtomicReference<>();
    private final CompletableFuture<Void> gracefulShutdown = new CompletableFuture<>();

    public GraalPyContextFactory(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    /**
     * Complete the members of the Java objects of a context: keyword-safe aliases, inherited public
     * methods, snake_case methods and getter properties, {@code await} on stages and publishers, and Java
     * exceptions caught by {@code except Exception}.
     *
     * @param context The context
     * @param classLoader The class loader of the application, whose compilations recorded the names
     */
    static void registerJavaObjectMembers(Context context, ClassLoader classLoader) {
        context.eval(JAVA_OBJECT_MEMBERS_SOURCE).executeVoid(PythonJavaInstanceMembers.of(classLoader));
    }

    /**
     * Create and initialize the GraalPy context.
     * This bean loads on startup due to the @Context annotation; generated Python code that runs
     * before the eager beans are initialized (type converters, beans of {@code processOnStartup}
     * executable methods) creates it earlier through {@link PythonRuntimeBootstrapConfigurer}.
     *
     * @param engine The engine
     * @param hostAccess The host access
     * @param contextConfiguration The GraalPy context configuration
     * @return The initialized GraalPy context
     */
    @io.micronaut.context.annotation.Context
    @Singleton
    @Named(PYTHON)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public org.graalvm.polyglot.Context graalPyContext(
        @Named(PYTHON) HostAccess hostAccess,
        @Named(PYTHON) Engine engine,
        GraalPyContextConfiguration contextConfiguration) {
        if (PythonContextRuntime.isInitialized() && PythonContextRuntime.isReuseContext()) {
            providedContext = true;
            // Reuse context: this is an optimization for reloading
            return PythonContextRuntime.getContext();
        }

        try {
            var classLoader = applicationContext.getClassLoader();
            LOG.debug("Building Primary GraalPy context");
            long now = System.currentTimeMillis();
            var context = buildContext(hostAccess, engine, classLoader, contextConfiguration);

            // Make context available to bridge classes
            runtime.set(PythonContextRuntime.setContext(context, classLoader));
            LOG.debug("Created Primary GraalPy Context in {}ms", System.currentTimeMillis() - now);
            return context;

        } catch (Exception e) {
            throw new ApplicationStartupException(
                "Failed to initialize GraalPy context: " + e.getMessage(), e);
        }
    }

    /**
     * Fail when the 'io' executor runs its tasks on virtual threads (see {@link PythonIoExecutorCheck}).
     * The executor is asked which threads its tasks run on, since its configuration does not say: a
     * {@code work-stealing} pool runs on platform threads whatever {@code virtual} says, and the workers of one that
     * names a {@code thread-factory-class} are the threads of that class, or virtual ones if it cannot be created.
     * When that cannot be found out, because the task did not run in time, was rejected, failed or ran on the thread
     * that submitted it, the configuration decides: {@code virtual} set on a pool other than {@code work-stealing}
     * fails, since its workers are virtual threads unless a thread factory class says otherwise; any other
     * configuration starts, with a warning.
     *
     * @param io            The 'io' executor
     * @param configuration Its configuration, or {@code null} when it has none
     */
    static void checkIoExecutorUsesPlatformThreads(ExecutorService io, @Nullable ExecutorConfiguration configuration) {
        Boolean virtual = runsOnVirtualThreads(io);
        if (virtual == null) {
            if (configuration != null && configuration.isVirtual() && configuration.getType() != ExecutorType.WORK_STEALING) {
                throw new ConfigurationException("Python code cannot run on virtual threads, and the '" + TaskExecutors.IO
                    + "' executor, which runs Python routes and calls, is configured with " + IO_VIRTUAL_PROPERTY
                    + "=true, and the type of its worker threads could not be verified. " + virtualIoRemedy(configuration) + ".");
            }
            LOG.warn("Could not verify the type of the worker threads of the '{}' executor, which runs Python routes and calls:"
                + " Python code cannot run on virtual threads.", TaskExecutors.IO);
        } else if (virtual) {
            throw new ConfigurationException("Python code cannot run on virtual threads, but the '" + TaskExecutors.IO
                + "' executor, which runs Python routes and calls, runs its tasks on them. " + virtualIoRemedy(configuration) + ".");
        }
    }

    /**
     * What to change so that the 'io' executor runs its tasks on platform threads.
     *
     * @param configuration The configuration of the 'io' executor, or {@code null} when it has none
     * @return The remedy, as a sentence without its full stop
     */
    private static String virtualIoRemedy(@Nullable ExecutorConfiguration configuration) {
        String threadFactoryClass = configuration == null ? null
            : configuration.getThreadFactoryClass().map(Class::getName).orElse(null);
        if (configuration != null && configuration.isVirtual()) {
            String remedy = "Set " + IO_VIRTUAL_PROPERTY + " to false (environment variable MICRONAUT_EXECUTORS_IO_VIRTUAL=false) or remove it";
            // the executor falls back to virtual threads when it cannot create the class
            return threadFactoryClass == null ? remedy
                : remedy + ", and check that its thread-factory-class " + threadFactoryClass + " can be created and creates platform threads";
        }
        if (threadFactoryClass != null) {
            return "Its thread-factory-class " + threadFactoryClass + " creates virtual threads: name one that creates platform threads";
        }
        return "Provide an '" + TaskExecutors.IO + "' executor that runs its tasks on platform threads";
    }

    /**
     * Whether an executor runs its tasks on virtual threads, from a task run on it. A task the executor runs on
     * the thread that submits it, as a saturated pool whose rejection policy is {@code CallerRunsPolicy} does, says
     * nothing about the threads of the executor.
     *
     * @param executor The executor
     * @return Whether the task ran on a virtual thread, or {@code null} when that could not be found out
     */
    private static @Nullable Boolean runsOnVirtualThreads(ExecutorService executor) {
        Thread caller = Thread.currentThread();
        try {
            Thread worker = executor.submit(Thread::currentThread).get(IO_EXECUTOR_PROBE_SECONDS, TimeUnit.SECONDS);
            if (worker == caller) {
                LOG.debug("A task run on the '{}' executor to check its threads ran on the thread that submitted it", TaskExecutors.IO);
                return null;
            }
            return worker.isVirtual();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (TimeoutException e) {
            LOG.debug("A task run on the '{}' executor to check its threads did not complete within {} seconds", TaskExecutors.IO, IO_EXECUTOR_PROBE_SECONDS);
            return null;
        } catch (ExecutionException | RejectedExecutionException e) {
            LOG.debug("Could not determine whether the '{}' executor runs on virtual threads", TaskExecutors.IO, e);
            return null;
        }
    }

    /**
     * Create a reusable GraalPy context and evaluate the requested application bootstrap script.
     *
     * @param classLoader The application class loader
     * @return The initialized GraalPy context
     * @throws IOException If the context cannot load application resources
     */
    public static Context bootstrapReusableContext(ClassLoader classLoader) throws IOException {
        return bootstrapReusableContext(classLoader, Map.of());
    }

    /**
     * Create a reusable GraalPy context and evaluate the requested application bootstrap script.
     *
     * @param classLoader The application class loader
     * @param options Additional GraalPy context options
     * @return The initialized GraalPy context
     * @throws IOException If the context cannot load application resources
     */
    public static Context bootstrapReusableContext(ClassLoader classLoader,
                                                   Map<String, String> options) throws IOException {
        return bootstrapReusableContext(classLoader, options, APPLICATION_MAIN);
    }

    /**
     * Create a reusable GraalPy context and evaluate the requested application bootstrap script.
     *
     * @param classLoader The application class loader
     * @param options Additional GraalPy context options
     * @param applicationMain The Python source resource to evaluate after the generated launcher
     * @return The initialized GraalPy context
     * @throws IOException If the context cannot load application resources
     */
    public static Context bootstrapReusableContext(ClassLoader classLoader,
                                                   Map<String, String> options,
                                                   String applicationMain) throws IOException {
        if (PythonContextRuntime.isInitialized() && PythonContextRuntime.isReuseContext()) {
            return PythonContextRuntime.getContext();
        }
        GraalPyContextConfiguration contextConfiguration = new GraalPyContextConfiguration();
        contextConfiguration.getBuilder().options(options);
        Engine engine = GraalPyEngineFactory.buildPythonEngine();
        Context context = null;
        try {
            context = buildContext(bootstrapHostAccess(classLoader), engine, classLoader, contextConfiguration, applicationMain);
        } finally {
            if (context == null) {
                // the engine was created for this context alone; the bootstrap failure propagates
                closeQuietly(engine);
            }
        }
        PythonContextRuntime.setReuseContext(true);
        PythonContextRuntime.setContext(context, classLoader);
        return context;
    }

    private static void closeQuietly(Engine engine) {
        try {
            engine.close(true);
        } catch (RuntimeException e) {
            LOG.warn("Failed to close the engine of a context that did not bootstrap", e);
        }
    }

    private static void closeQuietly(Context context) {
        try {
            context.close(true);
        } catch (RuntimeException e) {
            LOG.warn("Failed to close a context that did not bootstrap", e);
        }
    }

    private static void closeQuietly(VirtualFileSystem fileSystem) {
        try {
            fileSystem.close();
        } catch (IOException | RuntimeException e) {
            LOG.debug("Failed to close the file system of a context that was not built", e);
        }
    }

    /**
     * Builds a virtual file system with no context class loader on the calling thread. A file system that
     * extracts files registers a JVM shutdown hook to delete them, a thread created here that would otherwise
     * inherit the caller's context class loader, the application's, and keep it and every class it defined
     * reachable until the JVM exits; {@link VirtualFileSystem#close()} deletes the files but leaves the hook.
     *
     * @param builder The configured builder
     * @return The file system
     */
    static VirtualFileSystem buildVirtualFileSystem(VirtualFileSystem.Builder builder) {
        return withContextClassLoader(null, builder::build);
    }

    /**
     * Runs an action with the given context class loader on the calling thread. GraalVM and GraalPy create
     * threads that live as long as the JVM, such as shutdown hooks, on the thread that first needs them, and
     * a thread inherits the context class loader of the thread that created it.
     *
     * @param classLoader The context class loader for the action
     * @param action The action
     * @param <T> The result type
     * @return The result of the action
     */
    static <T> T withContextClassLoader(@Nullable ClassLoader classLoader, Supplier<T> action) {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(classLoader);
        try {
            return action.get();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static HostAccess bootstrapHostAccess(ClassLoader classLoader) {
        List<TargetTypeMapping<?>> mappings = (List) SoftServiceLoader.load(TargetTypeMapping.class, classLoader).collectAll();
        return new GraalPyHostAccessFactory().hostAccess(mappings, classLoader);
    }

    static Context buildContext(HostAccess hostAccess, Engine engine, ClassLoader classLoader) throws IOException {
        return buildContext(hostAccess, engine, classLoader, new GraalPyContextConfiguration());
    }

    static Context buildContext(HostAccess hostAccess,
                                Engine engine,
                                ClassLoader classLoader,
                                GraalPyContextConfiguration contextConfiguration) throws IOException {
        return buildContext(hostAccess, engine, classLoader, contextConfiguration, APPLICATION_MAIN);
    }

    static Context buildContext(HostAccess hostAccess,
                                Engine engine,
                                ClassLoader classLoader,
                                GraalPyContextConfiguration contextConfiguration,
                                @Nullable String applicationMain) throws IOException {
        System.setProperty("org.graalvm.python.vfs.allow_multiple", "true");
        System.setProperty("org.graalvm.python.vfs.multiple_vfs_checks_as_warning", "true");
        long now = System.currentTimeMillis();


        VirtualFileSystem fileSystem = buildVirtualFileSystem(VirtualFileSystem.newBuilder()
            .resourceDirectory(APPLICATION_PATH)
            .resourceClassLoader(classLoader));
        // the engine must not close under a context it does not know of yet, such as one a pool
        // warm-up builds while the application shuts down
        PythonContextRegistry.beginContextBuild(engine);
        Context context;
        try {
            Context.Builder builder = contextConfiguration.getBuilder()
                .apply(GraalPyResources.forVirtualFileSystem(fileSystem))
                // the virtual file system sets IOAccess without host sockets, which GraalPy's emulated POSIX
                // backend then reports as excluded: socket, select and getaddrinfo fail, and with them
                // Python HTTP clients and database drivers
                .extendIO(IOAccess.NONE, io -> io.allowHostSocketAccess(contextConfiguration.isAllowHostSocketAccess()))
                .logHandler(new GraalPySlf4jLogHandler())
                .allowExperimentalOptions(true)
                .allowCreateProcess(true)
                .allowEnvironmentAccess(EnvironmentAccess.INHERIT)
                .allowValueSharing(true)
                .allowPolyglotAccess(PolyglotAccess.ALL)
                // Allow access to host classes
                .allowHostAccess(hostAccess)
                .hostClassLoader(classLoader)
                .engine(engine)
                .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                // Python reaches Java through java.type(...) and "from a.b import C". By default the
                // filter accepts every class the application class loader can load, the application's
                // own packages included, which is what generated and user Python code needs.
                // graalpy.context.host-class-lookup narrows the libraries Python can look up: the filter
                // then keeps the JDK, Jakarta and framework packages the generated code depends on and
                // adds only the configured packages. The JDK stays visible, java.lang.Runtime and
                // ProcessBuilder included, and the context lets Python start processes and read the
                // environment: the setting is not a sandbox.
                .allowHostClassLookup(contextConfiguration.hostClassFilter());
            resolveVirtualEnvExecutable(System.getenv())
                .ifPresent(executable -> builder.option("python.Executable", executable.toString()));
            GraalPyContextCustomizers.load(classLoader)
                .forEach(customizer -> customizer.customize(builder));

            LOG.debug("Configured GraalPy Context.Builder in {}ms", System.currentTimeMillis() - now);

            now = System.currentTimeMillis();
            try {
                context = builder.build();
            } catch (RuntimeException e) {
                closeQuietly(fileSystem);
                throw e;
            }
            PythonContextRegistry.registerContext(context, fileSystem);
        } finally {
            PythonContextRegistry.endContextBuild(engine);
        }
        LOG.debug("GraalPy Context Built in {}ms", System.currentTimeMillis() - now);
        boolean bootstrapped = false;
        try {
            PythonContextRuntime.helper(context, "__micronaut_register_java_wrapper_view", JAVA_WRAPPER_VIEW_SOURCE)
                .executeVoid(ValueCoercible.class);
            // The per-context builtin is only needed by context-reuse tests. Avoid
            // evaluating another Python snippet during normal application startup.
            if (Boolean.getBoolean(CONTEXT_ID_PROPERTY)) {
                now = System.currentTimeMillis();
                String id = java.util.UUID.randomUUID().toString();
                context.eval(PYTHON, "import builtins; builtins.__MN_CTX_ID__ = '" + id + "'");
                LOG.debug("GraalPy Context ID registered in {}ms", System.currentTimeMillis() - now);
            }
            // Before any application code runs: Java objects answer to keyword-safe member aliases and to
            // the public methods GraalPy does not expose because a non-public superclass declares them, and
            // their exceptions to `except Exception`
            now = System.currentTimeMillis();
            registerJavaObjectMembers(context, classLoader);
            LOG.debug("GraalPy Java object members registered in {}ms", System.currentTimeMillis() - now);
            // Before the application modules import: the Java packages, types and annotations they import
            // are served by the finder of the runtime module, from the manifests the compiler wrote
            now = System.currentTimeMillis();
            PythonContextRuntime.installJavaImportFinder(context);
            LOG.debug("GraalPy Java import finder installed in {}ms", System.currentTimeMillis() - now);
            // Before the application modules import: name them after their source files on disk
            Value sourceRootLoader = installSourceRoots(context, fileSystem, contextConfiguration.getSourceRoots());
            // Try to load the generated pyronaut_application.py from META-INF
            now = System.currentTimeMillis();
            evaluateMain(classLoader, INTERNAL_MAIN, context, fileSystem, sourceRootLoader);
            if (applicationMain != null) {
                evaluateMain(classLoader, applicationMain, context, fileSystem, sourceRootLoader);
            }
            LOG.debug("GraalPy main.py evaluated in {}ms", System.currentTimeMillis() - now);
            // the dataclass wrappers the manifests record are registered by the first Java import, which
            // sources declaring only dataclasses may not make
            context.eval(REGISTER_INTEROP_TYPES_SOURCE);
            bootstrapped = true;
            return context;
        } finally {
            if (!bootstrapped) {
                // a context that failed to bootstrap has no bean to destroy it: close and unregister it
                // here, which closes its file system too; the bootstrap failure propagates whatever the close does
                closeQuietly(context);
                PythonContextRegistry.unregisterContext(context);
            }
        }
    }

    static Optional<Path> resolveVirtualEnvExecutable(Map<String, String> environment) {
        String virtualEnv = environment.get("VIRTUAL_ENV");
        if (virtualEnv == null || virtualEnv.isBlank()) {
            return Optional.empty();
        }
        Path venv = Path.of(virtualEnv);
        for (Path executable : List.of(
            venv.resolve("bin/python"),
            venv.resolve("Scripts/python.exe")
        )) {
            if (Files.isRegularFile(executable)) {
                return Optional.of(executable);
            }
        }
        return Optional.empty();
    }

    static void evaluateMain(ClassLoader classLoader, String mainPy, Context context, VirtualFileSystem vfs) throws IOException {
        evaluateMain(classLoader, mainPy, context, vfs, null);
    }

    /**
     * Executes a module of the virtual file system as {@code __main__}.
     *
     * @param classLoader The class loader of the virtual file system
     * @param mainPy The module file, relative to the source directory of the virtual file system
     * @param context The context
     * @param vfs The virtual file system
     * @param loaderType The loader class for the module, null for the source file loader
     * @throws IOException If the module cannot be read
     */
    static void evaluateMain(ClassLoader classLoader,
                             String mainPy,
                             Context context,
                             VirtualFileSystem vfs,
                             @Nullable Value loaderType) throws IOException {
        String mainPyPath = APPLICATION_SRC_PATH + mainPy;
        try (InputStream inputStream = classLoader
            .getResourceAsStream(mainPyPath)) {

            if (inputStream != null) {
                LOG.debug("Evaluating main.py {}", mainPyPath);
                String modulePath = Path.of(vfs.getMountPoint(), "src", mainPy).toString();
                Value loader = PythonContextRuntime.helper(context, "__micronaut_load_vfs_module", LOAD_VFS_MODULE_SOURCE);
                loader.executeVoid(modulePath, loaderType);
            }
        }
    }

    /**
     * Has the application modules of the virtual file system named after their source files in the given
     * directories (see {@link GraalPyContextConfiguration#getSourceRoots()}).
     *
     * @param context The context
     * @param vfs The virtual file system the modules import from
     * @param sourceRoots The directories holding the sources on disk
     * @return The loader class of the application modules, null when there are no source directories
     */
    static @Nullable Value installSourceRoots(Context context, VirtualFileSystem vfs, List<String> sourceRoots) {
        if (sourceRoots.isEmpty()) {
            return null;
        }
        long now = System.currentTimeMillis();
        Object[] arguments = new Object[sourceRoots.size() + 1];
        arguments[0] = Path.of(vfs.getMountPoint(), "src").toString();
        for (int i = 0; i < sourceRoots.size(); i++) {
            arguments[i + 1] = sourceRoots.get(i);
        }
        Value loaderType = PythonContextRuntime.helper(context, "_micronaut_install_source_roots").execute(arguments);
        LOG.debug("GraalPy source roots {} installed in {}ms", sourceRoots, System.currentTimeMillis() - now);
        return loaderType;
    }

    /**
     * The Python runtime of this application, bound to the primary context.
     * <p>
     * The runtime this factory installed, not the one generated code currently resolves: while a
     * nested application is running, the enclosing application still binds its pool and its asyncio
     * configuration to its own runtime. A provided (reused) context has no runtime of its own, its
     * runtime is the installed one.
     *
     * @param context The primary context
     * @return The runtime installed for the context
     */
    @Singleton
    PythonApplicationRuntime pythonRuntime(@Named(PYTHON) org.graalvm.polyglot.Context context) {
        PythonApplicationRuntime applicationRuntime = providedContext ? PythonApplicationRuntime.current() : this.runtime.get();
        if (applicationRuntime == null || !applicationRuntime.owns(context)) {
            throw new IllegalStateException("The Python runtime is not installed for the primary GraalPy context");
        }
        return applicationRuntime;
    }

    /**
     * Cleanup method called during application shutdown.
     * <p>
     * When the destroyed context is the one this factory built, the runtime of this application is
     * uninstalled right away, so generated code of an enclosing application (a nested
     * {@code ApplicationContext.run(...)} in a Python test) resolves its own runtime again, and the
     * context is closed once it is idle. Any other context, one of an enclosing application or a
     * reused one, is left alone.
     */
    @Override
    public void onDestroyed(BeanDestroyedEvent<Context> event) {
        if (PythonContextRuntime.isReuseContext() || providedContext) {
            // the context outlives this application: the Python scoped proxies of its beans must not
            var ctx = event.getBean();
            if (ctx != null) {
                PythonContextRegistry.forgetScopedProxies(ctx);
                PythonContextRuntime.forgetPooledClassInstances(ctx);
            }
            return;
        }
        var ctx = event.getBean();
        PythonApplicationRuntime installedRuntime = this.runtime.get();
        if (installedRuntime == null || !installedRuntime.owns(ctx) || !this.runtime.compareAndSet(installedRuntime, null)) {
            return;
        }
        PythonApplicationRuntime.uninstall(installedRuntime);
        PythonContextRegistry.closeWhenIdleAfterCurrentFrame(ctx, () -> closeContext(ctx));
        PythonMain.applicationClosed();
    }

    static void closeContext(Context ctx) {
        boolean closed = false;
        try {
            ctx.close(true);
            closed = true;
        } catch (IllegalStateException e) {
            LOG.warn("Unexpected failure while closing Python context", e);
            throw e;
        } catch (PolyglotException e) {
            if (!e.isCancelled()) {
                LOG.warn("Unexpected polyglot failure while closing Python context", e);
                throw e;
            }
            closed = true;
        } catch (AssertionError e) {
            LOG.warn("Unexpected assertion while closing Python context", e);
            throw e;
        } finally {
            if (closed) {
                PythonContextRegistry.unregisterContext(ctx);
            }
        }
    }

    @Override
    public CompletionStage<?> shutdownGracefully() {
        PythonApplicationRuntime applicationRuntime = this.runtime.get();
        Context ctx = applicationRuntime != null ? applicationRuntime.context() : null;
        if (ctx == null || PythonContextRuntime.isReuseContext()) {
            gracefulShutdown.complete(null);
            return gracefulShutdown;
        }
        if (gracefulShutdown.isDone()) {
            return gracefulShutdown;
        }
        PythonContextRegistry.onNoActiveExecutions(ctx, () -> gracefulShutdown.complete(null));
        return gracefulShutdown;
    }

    @Override
    public OptionalLong reportActiveTasks() {
        return OptionalLong.of(PythonContextRegistry.activeExecutions());
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

}
