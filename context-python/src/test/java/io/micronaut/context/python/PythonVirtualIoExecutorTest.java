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
import io.micronaut.context.DefaultBeanContext;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.executor.ExecutorType;
import io.micronaut.scheduling.executor.UserExecutorConfiguration;
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Python routes and calls run on the {@code io} executor, which therefore must not use virtual threads.
 */
final class PythonVirtualIoExecutorTest {

    @Test
    void anApplicationWhoseIoExecutorIsVirtualFailsToStart() {
        String message = startupFailure(Map.of(
            "micronaut.executors.io.virtual", true
        ));
        assertTrue(message.contains("micronaut.executors.io.virtual to false"), message);
        assertTrue(message.contains("MICRONAUT_EXECUTORS_IO_VIRTUAL=false"), message);
    }

    @Test
    void anIoExecutorWhoseThreadFactoryClassCreatesVirtualThreadsFailsToStart() {
        // the workers are the threads of the named factory, whether or not virtual is set
        for (boolean virtual : new boolean[] {true, false}) {
            String message = startupFailure(Map.of(
                "micronaut.executors.io.type", "cached",
                "micronaut.executors.io.virtual", virtual,
                "micronaut.executors.io.thread-factory-class", VirtualThreadFactory.class.getName()
            ));
            assertTrue(message.contains("thread-factory-class " + VirtualThreadFactory.class.getName()), message);
        }
    }

    @Test
    void aVirtualIoExecutorWhoseThreadFactoryClassCannotBeCreatedFailsToStart() {
        // the executor falls back to the virtual thread factory of its configuration
        String message = startupFailure(Map.of(
            "micronaut.executors.io.type", "cached",
            "micronaut.executors.io.virtual", true,
            "micronaut.executors.io.thread-factory-class", UninstantiableThreadFactory.class.getName()
        ));
        assertTrue(message.contains("micronaut.executors.io.virtual to false"), message);
        assertTrue(message.contains(UninstantiableThreadFactory.class.getName() + " can be created"), message);
    }

    @Test
    void aVirtualIoExecutorWhoseThreadsCannotBeCheckedFailsToStart() {
        // a task the executor does not run, as when every worker of a fixed pool stays busy
        ExecutorService unavailable = Executors.newSingleThreadExecutor();
        unavailable.shutdown();
        UserExecutorConfiguration configuration = UserExecutorConfiguration.of(TaskExecutors.IO, ExecutorType.FIXED);
        configuration.setVirtual(true);

        ConfigurationException failure = assertThrows(ConfigurationException.class,
            () -> GraalPyContextFactory.checkIoExecutorUsesPlatformThreads(unavailable, configuration));

        assertTrue(failure.getMessage().contains("could not be verified"), failure.getMessage());
        assertTrue(failure.getMessage().contains("micronaut.executors.io.virtual to false"), failure.getMessage());
    }

    @Test
    void aBusyVirtualIoExecutorThatRunsTheCheckOnTheCallerFailsToStart() throws Exception {
        // every worker is busy and the queue has no room: CallerRunsPolicy runs the check on the starting thread
        ThreadPoolExecutor io = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>(),
            Thread.ofVirtual().factory(), new ThreadPoolExecutor.CallerRunsPolicy());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            io.execute(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            ApplicationContext context = ApplicationContext.builder(Map.of("micronaut.executors.io.virtual", true)).build();
            context.registerSingleton(ExecutorService.class, io, Qualifiers.byName(TaskExecutors.IO));

            String message = startupFailure(context);

            assertTrue(message.contains("could not be verified"), message);
            assertTrue(message.contains("micronaut.executors.io.virtual to false"), message);
        } finally {
            release.countDown();
            io.shutdownNow();
        }
    }

    @Test
    void anIoExecutorWhoseThreadsCannotBeCheckedStartsWhenItIsNotConfiguredVirtual() {
        ExecutorService unavailable = Executors.newSingleThreadExecutor();
        unavailable.shutdown();
        UserExecutorConfiguration workStealing = UserExecutorConfiguration.of(TaskExecutors.IO, ExecutorType.WORK_STEALING);
        workStealing.setVirtual(true);

        assertDoesNotThrow(() -> GraalPyContextFactory.checkIoExecutorUsesPlatformThreads(unavailable, null));
        assertDoesNotThrow(() -> GraalPyContextFactory.checkIoExecutorUsesPlatformThreads(unavailable,
            UserExecutorConfiguration.of(TaskExecutors.IO, ExecutorType.FIXED)));
        // a work-stealing pool runs on platform threads whatever virtual says
        assertDoesNotThrow(() -> GraalPyContextFactory.checkIoExecutorUsesPlatformThreads(unavailable, workStealing));
    }

    @Test
    void anApplicationWhoseIoExecutorUsesPlatformThreadsStarts() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.executors.io.type", "cached",
            "micronaut.executors.io.virtual", false
        ))) {
            assertTrue(context.containsBean(Context.class, Qualifiers.byName(PYTHON)));
        }
    }

    @Test
    void aVirtualWorkStealingIoExecutorStarts() {
        // a work-stealing pool ignores the virtual thread factory and runs on platform threads
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.executors.io.type", "work-stealing",
            "micronaut.executors.io.virtual", true
        ))) {
            assertTrue(context.containsBean(Context.class, Qualifiers.byName(PYTHON)));
            assertFalse(runsOnVirtualThread(context.getBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.IO))));
        }
    }

    @Test
    void aVirtualIoExecutorWithAThreadFactoryClassStarts() {
        // a configured thread factory class replaces the virtual thread factory
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.executors.io.type", "cached",
            "micronaut.executors.io.virtual", true,
            "micronaut.executors.io.thread-factory-class", PlatformThreadFactory.class.getName()
        ))) {
            assertTrue(context.containsBean(Context.class, Qualifiers.byName(PYTHON)));
            assertFalse(runsOnVirtualThread(context.getBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.IO))));
        }
    }

    @Test
    void aVirtualBlockingExecutorDoesNotStopTheApplication() {
        // a Python call started on a virtual thread of the blocking executor moves to the io executor
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.executors.blocking.type", "thread_per_task",
            "micronaut.executors.blocking.virtual", true
        ))) {
            assertTrue(context.containsBean(Context.class, Qualifiers.byName(PYTHON)));
        }
    }

    @Test
    void aPlatformIoExecutorBuiltFromThePythonContextStarts() throws Exception {
        // the executor is resolved once the primary context is a bean, not while it is being created
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            PythonConfiguredIoExecutor.ENABLED, true
        ))) {
            ExecutorService io = context.getBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.IO));
            assertEquals(PythonConfiguredIoExecutor.THREAD_NAME,
                io.submit(() -> Thread.currentThread().getName()).get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void aVirtualIoExecutorBuiltFromThePythonContextFailsToStart() {
        String message = startupFailure(Map.of(
            PythonConfiguredIoExecutor.ENABLED, true,
            PythonConfiguredIoExecutor.VIRTUAL, true
        ));
        assertTrue(message.contains("runs its tasks on them"), message);
    }

    @Test
    void anApplicationWithoutPythonMayUseAVirtualIoExecutor() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            PythonConfiguration.ENABLED_PROPERTY, false,
            "micronaut.executors.io.virtual", true
        ))) {
            assertFalse(context.containsBean(Context.class, Qualifiers.byName(PYTHON)));
        }
    }

    private static boolean runsOnVirtualThread(ExecutorService executor) {
        try {
            return executor.submit(() -> Thread.currentThread().isVirtual()).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A thread factory class an executor configuration names.
     */
    public static final class PlatformThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable runnable) {
            return Thread.ofPlatform().daemon().unstarted(runnable);
        }
    }

    private static String startupFailure(Map<String, Object> properties) {
        return startupFailure(ApplicationContext.builder(properties).build());
    }

    private static String startupFailure(ApplicationContext context) {
        RuntimeException failure;
        try {
            failure = assertThrows(RuntimeException.class, context::start);
        } finally {
            // the check runs after the primary GraalPy context is created: close it
            ((DefaultBeanContext) context).stopFailedStart(List.of());
        }
        Throwable cause = failure;
        while (cause != null && !(cause instanceof ConfigurationException)) {
            cause = cause.getCause();
        }
        assertNotNull(cause, () -> "the startup failure must come from the configuration: " + failure);
        return cause.getMessage();
    }

    /**
     * A thread factory class that creates virtual threads.
     */
    public static final class VirtualThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable runnable) {
            return Thread.ofVirtual().unstarted(runnable);
        }
    }

    /**
     * A thread factory class without a constructor that can be called without arguments.
     */
    public static final class UninstantiableThreadFactory implements ThreadFactory {
        public UninstantiableThreadFactory(String name) {
            // never called
        }

        @Override
        public Thread newThread(Runnable runnable) {
            return Thread.ofPlatform().unstarted(runnable);
        }
    }
}
