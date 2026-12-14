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
package io.micronaut.runtime;

import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.DevelopmentMode;
import io.micronaut.context.env.Environment;
import io.micronaut.runtime.exceptions.ApplicationStartupException;
import jakarta.annotation.PreDestroy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A launcher that may not exit the JVM when the application fails to start, as in the test environment, stops the
 * context before it reports the failure: the caller is handed no context to stop, and the threads of the beans the
 * failed start created, as those of an event loop, would otherwise keep the JVM alive after its {@code main} method
 * ended.
 */
@Timeout(30)
class MicronautStartupFailureTest {

    @AfterEach
    void endThread() throws InterruptedException {
        ThreadHolder holder = ThreadHolder.LAST.getAndSet(null);
        if (holder != null) {
            holder.end();
        }
    }

    @Test
    void aFailedStartInTheTestEnvironmentStopsTheContext() throws InterruptedException {
        ApplicationStartupException failure = assertThrows(ApplicationStartupException.class, () -> Micronaut.build(new String[0])
            .deduceEnvironment(false)
            .environments(Environment.TEST)
            .properties(java.util.Map.of("spec.name", "MicronautStartupFailureTest"))
            .start());

        assertEquals("start failed", rootCause(failure).getMessage());
        ThreadHolder holder = ThreadHolder.LAST.get();
        assertNotNull(holder, "the bean the failing bean needs was created");
        assertTrue(holder.thread.join(java.time.Duration.ofSeconds(10)), "the non-daemon thread of the bean still runs");
        assertTrue(holder.destroyed, "the bean was not destroyed");
    }

    @Test
    void aFailedStartInDevelopmentModeIsLeftToTheDevelopmentLauncher() throws InterruptedException {
        assertThrows(ApplicationStartupException.class, () -> Micronaut.build(new String[0])
            .deduceEnvironment(false)
            .properties(java.util.Map.of("spec.name", "MicronautStartupFailureTest", DevelopmentMode.PROPERTY, true))
            .start());

        ThreadHolder holder = ThreadHolder.LAST.get();
        assertNotNull(holder);
        assertFalse(holder.destroyed, "the development launcher cleans up a failed start, with the beans it retains");
        assertTrue(holder.thread.isAlive());
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    /**
     * Holds a thread that is not a daemon, as an event loop does, until it is destroyed.
     */
    @Context
    @Requires(property = "spec.name", value = "MicronautStartupFailureTest")
    static class ThreadHolder {
        static final AtomicReference<ThreadHolder> LAST = new AtomicReference<>();

        final CountDownLatch ended = new CountDownLatch(1);
        final Thread thread;
        volatile boolean destroyed;

        ThreadHolder() {
            thread = new Thread(() -> {
                try {
                    ended.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "startup-failure-test");
            thread.setDaemon(false);
            thread.start();
            LAST.set(this);
        }

        @PreDestroy
        void destroy() {
            destroyed = true;
            ended.countDown();
        }

        void end() throws InterruptedException {
            ended.countDown();
            thread.join(TimeUnit.SECONDS.toMillis(10));
        }
    }

    /**
     * Fails the start of the context, after the bean that holds the thread was created for it.
     */
    @Context
    @Requires(property = "spec.name", value = "MicronautStartupFailureTest")
    static class FailingBean {
        FailingBean(ThreadHolder holder) {
            throw new IllegalStateException("start failed");
        }
    }
}
