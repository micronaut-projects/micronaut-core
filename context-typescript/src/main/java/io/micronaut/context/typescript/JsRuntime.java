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
import io.micronaut.context.BeanContext;
import io.micronaut.context.DefaultBeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.context.event.BeanPreDestroyEvent;
import io.micronaut.context.event.BeanPreDestroyEventListener;
import io.micronaut.context.polyglot.TargetTypeMapping;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.runtime.graceful.GracefulShutdownCapable;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Engine;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;

/**
 * The JavaScript of an application: one engine, and a context on each event loop that {@link JsEventLoopExecutors}
 * supplies, with the modules the build wrote to the class path. It starts with an application that has a bean written in
 * TypeScript, or test files written in TypeScript, and an application without either never starts it. Starting waits for every event loop to create its
 * context, which an event loop cannot do: the first request would otherwise create the bean it is routed to, and the
 * runtime with it, on the loop that serves it.
 *
 * @since 5.4.0
 */
@Context
@BootstrapContextCompatible
@Requires(condition = JsRuntimeCondition.class)
@Experimental
@UsedByGeneratedCode
public final class JsRuntime implements AutoCloseable, BeanPreDestroyEventListener<JsBeanHolder>, GracefulShutdownCapable {

    // The applications of this JVM that run JavaScript. A static method has no bean to tell it which one it belongs to.
    private static final Duration DEVELOPMENT_BLOCKED_LOOP_WARNING = Duration.ofSeconds(2);
    private static final List<JsRuntime> RUNNING = new CopyOnWriteArrayList<>();

    private final Engine engine;
    private final @Nullable JsCoverage coverage;
    private final JsModuleFileSystem modules;
    private final JsEventLoopGroup group;
    private final @Nullable JsBlockedLoopWatch blockedLoopWatch;
    private final BeanContext context;

    /**
     * @param executors The threads the event loops run on
     * @param beanContext The context, for the class loader the modules are read with
     * @param blockingExecutor Runs the blocking calls of Java. Each gets a virtual thread when there is none.
     * @param mappings How an object of JavaScript handed to a Java method becomes the Java type the method declares.
     *     The build writes one for every TypeScript class whose objects are data.
     * @param functions The functional interfaces of Java that TypeScript may hand a function to, which the build
     *     lists for every compilation
     * @param configuration How the TypeScript of the application runs
     * @param httpClient Sends what TypeScript fetches, where the application has an HTTP client
     */
    JsRuntime(JsEventLoopExecutors executors,
              BeanContext beanContext,
              @Named(TaskExecutors.BLOCKING) BeanProvider<ExecutorService> blockingExecutor,
              List<TargetTypeMapping<?>> mappings,
              List<JsFunctionTypes> functions,
              JsConfiguration configuration,
              BeanProvider<JsHttpClient> httpClient) {
        this.context = beanContext;
        // A Java exception that only passed through JavaScript arrives as the exception it is, and an error of
        // JavaScript as the Java exception the build wrote for its class
        List<JsExceptionMapping<?>> errors = new ArrayList<>();
        for (TargetTypeMapping<?> mapping : mappings) {
            if (mapping instanceof JsExceptionMapping<?> error) {
                errors.add(error);
            }
        }
        JsModuleFileSystem modules = JsModuleFileSystem.ofClassPath(beanContext.getClassLoader());
        // the Java classes the contexts may look up, and the variables of the environment they are given
        modules.access(JsAccess.of(configuration, modules));
        if (beanContext instanceof ApplicationContext application && application.getEnvironment().isDevelopmentMode()) {
            // a development mode gives a module that is running what its methods do after an edit
            modules.patchable();
        }
        JsCoverage counted = JsCoverage.in(configuration.getCoverage());
        Engine created;
        try {
            created = engine(configuration, new JsExceptions(errors, modules), counted);
        } catch (RuntimeException e) {
            if (counted != null) {
                counted.discard();
            }
            throw e;
        }
        // what was made is closed again where the run time cannot be created: the loops, the engine and the file the
        // coverage tool writes
        JsEventLoopGroup made = null;
        try {
            // another language of the application may have mappings of its own, which say nothing about JavaScript
            List<TargetTypeMapping<?>> data = mappings.stream()
                .filter(mapping -> JsDataObject.class.isAssignableFrom(mapping.targetType()) || JsBeanHolder.class.isAssignableFrom(mapping.targetType())
                    || mapping instanceof JsEnumMapping<?>)
                .toList();
            made = JsEventLoopGroup.create(created, executors.executors(), modules,
                JsEventLoop.hostAccess(data, functions), blockingExecutor.isPresent() ? blockingExecutor.get() : null);
            this.group = made;
            started(made, mappings, httpClient, configuration, beanContext);
            this.blockedLoopWatch = blockedLoopWatch(configuration, beanContext, made);
        } catch (RuntimeException | Error e) {
            if (made != null) {
                try {
                    made.close();
                } catch (RuntimeException suppressed) {
                    e.addSuppressed(suppressed);
                }
            }
            created.close(true);
            if (counted != null) {
                counted.discard();
            }
            throw e;
        }
        this.engine = created;
        this.coverage = counted;
        this.modules = modules;
        RUNNING.add(this);
    }

    // Tells the loops of a group that started what the application has for them
    private static void started(JsEventLoopGroup group, List<TargetTypeMapping<?>> mappings, BeanProvider<JsHttpClient> httpClient, JsConfiguration configuration,
                                BeanContext beanContext) {
        List<JsJavaBaseMapping<?>> javaBases = new ArrayList<>();
        for (TargetTypeMapping<?> mapping : mappings) {
            if (mapping instanceof JsJavaBaseMapping<?> javaBase) {
                javaBases.add(javaBase);
            }
        }
        group.javaBases(javaBases);
        httpClient.ifPresent(group::httpClient);
        List<JsClassMapping<?>> classes = new ArrayList<>();
        for (TargetTypeMapping<?> mapping : mappings) {
            if (mapping instanceof JsClassMapping<?> known) {
                classes.add(known);
            }
        }
        group.laterSubclasses(classes);
        // a method marked to run on an executor runs in a worker context of it, on the threads of that executor
        group.workers(name -> beanContext.findBean(ExecutorService.class, Qualifiers.byName(name)).orElse(null), configuration.getWorkers());
    }

    private static @Nullable JsBlockedLoopWatch blockedLoopWatch(JsConfiguration configuration, BeanContext beanContext, JsEventLoopGroup group) {
        Duration limit = configuration.getBlockedLoopWarning();
        if (limit == null && beanContext instanceof ApplicationContext application && application.getEnvironment().getActiveNames().contains(Environment.DEVELOPMENT)) {
            limit = DEVELOPMENT_BLOCKED_LOOP_WARNING;
        }
        if (limit == null || limit.isZero() || limit.isNegative()) {
            return null;
        }
        List<JsBlockedLoopWatch.Loop> watched = new ArrayList<>();
        for (JsEventLoop loop : group.loops()) {
            // behind a wait as well: a loop that waits for another has not come back
            watched.add(new JsBlockedLoopWatch.Loop("#" + loop.index(), loop::queue));
        }
        return new JsBlockedLoopWatch(watched, limit);
    }

    private static Engine engine(JsConfiguration configuration, JsExceptions exceptions, @Nullable JsCoverage coverage) {
        Engine.Builder builder = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(exceptions);
        String inspect = configuration.getInspect();
        if (inspect == null) {
            return coverage == null ? builder.build() : coverage.build(builder);
        }
        try {
            builder.option("inspect", inspect).option("inspect.Suspend", Boolean.toString(configuration.isInspectSuspend()));
            return coverage == null ? builder.build() : coverage.build(builder);
        } catch (IllegalArgumentException e) {
            // the engine knows no such option where the inspector is not there
            String message = String.valueOf(e.getMessage());
            throw new IllegalStateException("A debugger cannot attach as [" + JsConfiguration.PREFIX + ".inspect] asks: " + message
                + (message.contains("Could not find option") ? ". The inspector of GraalVM, org.graalvm.polyglot:inspect, has to be on the class path" : ""), e);
        }
    }

    /**
     * Gives what calls the static methods of a TypeScript class, for the Java type the build generates. A method of
     * a bean reaches the event loops through its bean. A static method has none, so the application is found here:
     * the one whose event loop the calling thread is, or else the only one of this JVM that runs TypeScript. A context
     * that only reads the configuration of an application does not count beside the application.
     *
     * @param module The absolute path of the module that exports the class
     * @param exportName The name the class is exported with
     * @return The class, to call its static methods on
     * @throws IllegalStateException If no application runs TypeScript, or several do and the calling thread is an
     *     event loop of none of them
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    public static JsBean statics(String module, String exportName) {
        return running("A static method", module, exportName).statics(module, exportName);
    }

    /**
     * Gives what calls a method of a TypeScript class whose objects are data, for the Java type the build generates.
     * The Java object is a copy and runs no JavaScript, so the method runs on a JavaScript object of the class that
     * is created from the copy for the call, and what the method assigned is read back into the copy afterwards. The
     * application is found as {@link #statics(String, String)} finds it. The call runs on the calling thread if that
     * is an event loop, and on a loop of the application otherwise, which the caller waits for.
     *
     * @param data The object of the generated type
     * @param module The absolute path of the module that exports the class
     * @param exportName The name the class is exported with
     * @return What calls one method on a JavaScript object created from the data
     * @throws IllegalStateException If no application runs TypeScript, or several do and the calling thread is an
     *     event loop of none of them
     */
    public static JsBean data(JsDataObject data, String module, String exportName) {
        return JsBean.ofData(running("A method", module, exportName), data, module, exportName);
    }

    // The event loops of the application a call is for, which nothing but the calling thread says
    private static JsEventLoopGroup running(String what, String module, String exportName) {
        JsRuntime only = null;
        JsRuntime ofConfiguration = null;
        int running = 0;
        int ofConfigurations = 0;
        for (JsRuntime runtime : RUNNING) {
            if (runtime.group.current() != null) {
                return runtime.group;
            }
            if (!runtime.context.isRunning() && runtime.context instanceof DefaultBeanContext context && context.isStoppingOrStopped()) {
                // the start of the application failed, and nothing closes it
                continue;
            }
            if (JsContextConfigurer.isOfConfiguration(runtime.context)) {
                ofConfiguration = runtime;
                ofConfigurations++;
                continue;
            }
            only = runtime;
            running++;
        }
        if (only == null) {
            only = ofConfiguration;
            running = ofConfigurations;
        }
        if (only != null && running == 1) {
            return only.group;
        }
        throw new IllegalStateException(what + " of the TypeScript class [" + exportName + "] of [" + module + "] cannot run: "
            + (running == 0 ? "no application that has beans written in TypeScript is running"
            : running + " applications in this JVM run TypeScript, and the calling thread is an event loop of none of them. "
            + "Call the method from a TypeScript bean, or on an event loop of the application that is meant"));
    }

    /**
     * Finds the application that has a bean which nobody gave its event loops: a context that is built without bean
     * events, as one that only reads configuration may be, tells no listener of the beans it creates. If it starts no
     * bean ahead of its use either, the run time starts here.
     *
     * @param holder The Java object of the bean
     * @return The application and the definition of the bean, or null where no running application has it as a bean
     */
    @SuppressWarnings("resource") // the run time is a bean of the context, which closes it
    static @Nullable Registered registered(Object holder) {
        for (JsRuntime runtime : RUNNING) {
            Registered registered = runtime.context.findBeanRegistration(holder)
                .map(registration -> new Registered(runtime.group, registration.getBeanDefinition()))
                .orElse(null);
            if (registered != null) {
                return registered;
            }
        }
        for (BeanContext context : JsContextConfigurer.contexts()) {
            BeanDefinition<Object> definition = context.findBeanRegistration(holder).map(BeanRegistration::getBeanDefinition).orElse(null);
            if (definition == null) {
                continue;
            }
            JsRuntime runtime = context.findBean(JsRuntime.class).orElse(null);
            if (runtime != null) {
                return new Registered(runtime.group, definition);
            }
        }
        return null;
    }

    /**
     * Tells the applications of this JVM that Micronaut has injected an object of a class the configuration is bound
     * to, for the Java type the build generates: the first time, when no event loop has a copy of it yet, and each
     * time the configuration changes. The copies the event loops have are then brought up to date.
     *
     * @param data The object of the generated type
     */
    public static void dataInjected(Object data) {
        if (data instanceof JsSharedData shared) {
            for (JsRuntime runtime : RUNNING) {
                runtime.group.dataInjected(shared);
            }
        }
    }

    /**
     * Reads the stack of a JavaScript error, as its {@code stack} property holds it, into frames that name the
     * TypeScript source and line. A test runner written in JavaScript hands the failure of a test over as data.
     *
     * @param stack The text of the stack
     * @return The frames
     */
    public StackTraceElement[] stackTrace(String stack) {
        return modules.stackTrace(stack);
    }

    /**
     * @return The modules of the application, for what runs tests: a test replaces a module for the event loop it
     *     runs on, see {@link JsModuleFileSystem#standIn(String, String)}
     */
    @Internal
    public JsModuleFileSystem moduleFileSystem() {
        return modules;
    }

    /**
     * @return The event loops
     */
    public JsEventLoopGroup group() {
        return group;
    }

    /**
     * Listens for the beans written in TypeScript that are about to be destroyed, and does nothing with them. A
     * context destroys what listens for destruction last, and a bean runs what precedes its destruction on the event
     * loops: so the contexts are closed after the beans that still need them.
     *
     * @param event The event
     * @return The bean
     */
    @Override
    public JsBeanHolder onPreDestroy(BeanPreDestroyEvent<JsBeanHolder> event) {
        return event.getBean();
    }

    /**
     * Waits for the JavaScript that is running to finish, before an application that shuts down gracefully closes:
     * what was queued for the event loops has run, no call of Java waits for a promise of TypeScript, and no
     * TypeScript awaits what Java gives later, on any event loop or in any worker context. The loops are the threads
     * that serve requests where there is a server, and threads of the run time where there is none; either way what
     * is in flight on them is known here, and not to whoever supplies the threads.
     *
     * <p>The loops go on taking calls as they wait: a request the server still answers may need them. They are
     * closed when the application is, see {@link #close()}. A timer that has not fired is not waited for.</p>
     *
     * @return A stage that completes when the loops have nothing left to finish
     */
    @Override
    public CompletionStage<?> shutdownGracefully() {
        try {
            return group.idle();
        } catch (RuntimeException e) {
            // the loops take no more tasks: nothing of theirs can finish
            return CompletableFuture.completedFuture(null);
        }
    }

    /**
     * @return How many calls the event loops and the worker contexts have begun and not finished
     */
    @Override
    public OptionalLong reportActiveTasks() {
        return OptionalLong.of(group.unfinished());
    }

    /**
     * Closes the contexts at once: what the event loops had queued runs first, and what waits for something that
     * arrives later is given up. An application that is to finish such work first shuts down gracefully, see
     * {@link #shutdownGracefully()}.
     */
    @Override
    @PreDestroy
    public void close() {
        RUNNING.remove(this);
        // the engine is closed, and the report written, whatever fails before
        boolean closed = false;
        try {
            if (blockedLoopWatch != null) {
                blockedLoopWatch.close();
            }
            group.close();
            closed = true;
        } finally {
            try {
                // a context the group could not close is cancelled with the engine
                engine.close(!closed);
            } finally {
                if (coverage != null) {
                    // the tool wrote what the engine counted as it closed
                    coverage.write(modules::sourceLines, modules::emitted);
                }
            }
        }
    }

    /**
     * Listens for the objects of classes the configuration is bound to that are about to be destroyed, and has the
     * event loops drop the copies they made of them. Micronaut destroys such a bean where it is refreshed, and binds
     * another when it is next asked for: without this every loop would keep a copy of each one that ever was.
     */
    @Singleton
    @Requires(beans = JsRuntime.class)
    @Internal
    static final class SharedDataListener implements BeanPreDestroyEventListener<JsSharedData> {

        @Override
        public JsSharedData onPreDestroy(BeanPreDestroyEvent<JsSharedData> event) {
            JsSharedData data = event.getBean();
            // as the loops were told that it was injected: a run time that has closed is no longer among them
            for (JsRuntime runtime : RUNNING) {
                runtime.group.dataDestroyed(data);
            }
            return data;
        }
    }

    /**
     * A bean of a running application.
     *
     * @param group The event loops of the application
     * @param definition The definition of the bean
     */
    record Registered(JsEventLoopGroup group, BeanDefinition<Object> definition) {
    }
}
