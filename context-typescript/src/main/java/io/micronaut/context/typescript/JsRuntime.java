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

import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.polyglot.TargetTypeMapping;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Named;
import org.graalvm.polyglot.Engine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * The JavaScript of an application: one engine, and a context on each event loop that {@link JsEventLoopExecutors}
 * supplies, with the modules the build wrote to the class path. It starts with an application that has a bean written in
 * TypeScript, and an application without one never starts it. Starting waits for every event loop to create its
 * context, which an event loop cannot do: the first request would otherwise create the bean it is routed to, and the
 * runtime with it, on the loop that serves it.
 */
@Context
@Requires(beans = JsBeanHolder.class)
@Experimental
public final class JsRuntime implements AutoCloseable {

    private final Engine engine;
    private final JsModuleFileSystem modules;
    private final JsEventLoopGroup group;

    /**
     * @param executors The threads the event loops run on
     * @param beanContext The context, for the class loader the modules are read with
     * @param blockingExecutor Runs the blocking calls of Java. Each gets a virtual thread when there is none.
     * @param mappings How an object of JavaScript handed to a Java method becomes the Java type the method declares.
     *     The build writes one for every TypeScript class whose objects are data.
     */
    JsRuntime(JsEventLoopExecutors executors,
              BeanContext beanContext,
              @Named(TaskExecutors.BLOCKING) BeanProvider<ExecutorService> blockingExecutor,
              List<TargetTypeMapping<?>> mappings) {
        // A Java exception that only passed through JavaScript arrives as the exception it is, and an error of
        // JavaScript as the Java exception the build wrote for its class
        List<JsExceptionMapping<?>> errors = new ArrayList<>();
        for (TargetTypeMapping<?> mapping : mappings) {
            if (mapping instanceof JsExceptionMapping<?> error) {
                errors.add(error);
            }
        }
        JsModuleFileSystem modules = JsModuleFileSystem.ofClassPath(beanContext.getClassLoader());
        Engine created = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(errors, modules)).build();
        try {
            // another language of the application may have mappings of its own, which say nothing about JavaScript
            List<TargetTypeMapping<?>> data = mappings.stream().filter(mapping -> JsDataObject.class.isAssignableFrom(mapping.targetType())).toList();
            this.group = JsEventLoopGroup.create(created, executors.executors(), modules,
                JsEventLoop.hostAccess(data), blockingExecutor.isPresent() ? blockingExecutor.get() : null);
        } catch (RuntimeException e) {
            created.close();
            throw e;
        }
        this.engine = created;
        this.modules = modules;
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
     * @return The event loops
     */
    public JsEventLoopGroup group() {
        return group;
    }

    @Override
    @PreDestroy
    public void close() {
        group.close();
        engine.close();
    }
}
