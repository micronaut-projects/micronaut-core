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
import io.micronaut.context.RuntimeBeanDefinition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Micronaut holds a lock as it creates a singleton, and as it destroys a refreshable bean. An event loop that needs the
 * bean stops at the lock, and the thread that holds it does not wait for that loop.
 */
class JsBeanLockTest {

    private static final String MODULE = "/app/services.js";
    private static final String SOURCE = """
        export class Service {
            constructor() { this.state = "new"; }
            start() { this.state = "started"; }
            async startLater() {
                await new Promise(resolve => setTimeout(resolve, 500));
                this.state = "started later";
            }
            startSlowly() {
                const until = Date.now() + 500;
                while (Date.now() < until) { }
                this.state = "started slowly";
            }
            async failLater() {
                await new Promise(resolve => setTimeout(resolve, 500));
                throw new RangeError("not started");
            }
            count(counter) { this.state = "started as " + counter.next(); }
            status() { return this.state; }
            stop(stopped) { stopped.incrementAndGet(); }
        }
        export class Counter {
            constructor() { this.last = 0; }
            next() { return ++this.last; }
        }
        """;

    private URLClassLoader classLoader;
    private ApplicationContext context;
    private JsEventLoopGroup group;

    @BeforeEach
    void start(@TempDir Path classes) throws IOException {
        Path module = classes.resolve("META-INF/micronaut/typescript/modules" + MODULE);
        Files.createDirectories(module.getParent());
        Files.writeString(module, SOURCE);
        classLoader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, JsBeanLockTest.class.getClassLoader());
        context = ApplicationContext.builder(classLoader).singletons(new Present()).start();
        group = context.getBean(JsRuntime.class).group();
    }

    @AfterEach
    void stop() throws IOException {
        context.close();
        classLoader.close();
    }

    @Test
    void aThreadThatCreatesASingletonDoesNotWaitForTheLoopThatAsksForIt() throws Exception {
        CountDownLatch creating = new CountDownLatch(1);
        define(Service.class, () -> {
            creating.countDown();
            // the lock of the singleton is held, as it is while Micronaut creates what the bean depends on
            sleep(100);
            return new Service(bean -> bean.callDuringCreation("start", new Object[0]));
        });

        CompletableFuture<String> onThread = CompletableFuture.supplyAsync(() -> context.getBean(Service.class).status());
        assertTrue(creating.await(10, TimeUnit.SECONDS));
        CompletableFuture<String> onLoop = group.loops().get(0).submit(() -> context.getBean(Service.class).status());

        assertEquals("started", onLoop.get(20, TimeUnit.SECONDS));
        assertEquals("started", onThread.get(20, TimeUnit.SECONDS));
    }

    // The method called at creation calls the one object of another bean, on a loop that asks for the first bean
    @Test
    void aLoopThatCreatesASingletonHoldsNoLockAsItCreatesItsObject() throws Exception {
        define(Counter.class, Counter::new);
        Counter counter = context.getBean(Counter.class);
        JsEventLoop home = counter.bean.home.get();
        JsEventLoop other = group.loops().stream().filter(loop -> loop != home).findFirst().orElseThrow();
        CountDownLatch creating = new CountDownLatch(1);
        define(Service.class, () -> {
            creating.countDown();
            sleep(100);
            return new Service(bean -> bean.callDuringCreation("count", new Object[]{counter}));
        });

        CompletableFuture<String> onOther = other.submit(() -> context.getBean(Service.class).status());
        assertTrue(creating.await(10, TimeUnit.SECONDS));
        CompletableFuture<String> onHome = home.submit(() -> context.getBean(Service.class).status());

        // each loop has an object of its own, which is counted once
        assertTrue(onOther.get(20, TimeUnit.SECONDS).startsWith("started as "));
        assertTrue(onHome.get(20, TimeUnit.SECONDS).startsWith("started as "));
        for (JsEventLoop loop : group.loops()) {
            loop.submit(() -> true).get(20, TimeUnit.SECONDS);
        }
        assertEquals(group.size() + 1, counter.next());
    }

    @Test
    void aThreadWaitsForLoopsThatTakeTheirTime() {
        define(Service.class, () -> new Service(bean -> bean.callDuringCreation("startLater", new Object[0])));
        assertEveryObject("started later", context.getBean(Service.class));
    }

    @Test
    void aThreadWaitsForLoopsThatAreBusy() {
        define(Service.class, () -> new Service(bean -> bean.callDuringCreation("startSlowly", new Object[0])));
        assertEveryObject("started slowly", context.getBean(Service.class));
    }

    @Test
    void aMethodThatFailsLateFailsTheBean() {
        define(Service.class, () -> new Service(bean -> bean.callDuringCreation("failLater", new Object[0])));
        assertTrue(assertThrows(RuntimeException.class, () -> context.getBean(Service.class)).getMessage().contains("not started"));
    }

    @Test
    void aThreadThatDestroysABeanDoesNotWaitForALoopThatWaitsForItsLock() throws Exception {
        define(Service.class, () -> new Service(bean -> { }));
        Service service = context.getBean(Service.class);
        for (JsEventLoop loop : group.loops()) {
            loop.submit(service::status).get(10, TimeUnit.SECONDS);
        }
        AtomicInteger stopped = new AtomicInteger();
        ReentrantLock lock = new ReentrantLock();
        CompletableFuture<Boolean> passed;
        lock.lock();
        try {
            passed = group.loops().get(0).submit(() -> {
                lock.lock();
                lock.unlock();
                return true;
            });
            service.bean.callOnEveryObject("stop", new Object[]{stopped});
        } finally {
            lock.unlock();
        }
        assertTrue(passed.get(10, TimeUnit.SECONDS));
        // the loop comes to it once it has the lock
        group.loops().get(0).submit(() -> true).get(10, TimeUnit.SECONDS);
        assertEquals(group.size(), stopped.get());
    }

    private void assertEveryObject(String status, Service service) {
        for (JsEventLoop loop : group.loops()) {
            Object[] nothing = new Object[0];
            try {
                assertEquals(status, loop.submit(() -> service.bean.held(loop).invokeMember("status", nothing).asString()).join());
            } catch (CompletionException e) {
                throw new AssertionError("The object of a loop was not created", e);
            }
        }
    }

    private <T> void define(Class<T> type, Supplier<T> creates) {
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(type, creates).singleton(true).build());
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * What the build writes for a class with an object on every loop.
     */
    static final class Service implements JsBeanHolder {

        private final JsBean bean = new JsBean(MODULE, "Service");

        Service(Consumer<JsBean> creation) {
            creation.accept(bean);
        }

        String status() {
            return bean.call("status", String.class, new Object[0]);
        }

        @Override
        public JsBean micronautJsBean() {
            return bean;
        }
    }

    /**
     * Has the run time start.
     */
    static final class Present implements JsBeanHolder {

        private final JsBean bean = new JsBean(MODULE, "Present");

        @Override
        public JsBean micronautJsBean() {
            return bean;
        }
    }

    /**
     * What the build writes for a class with one object.
     */
    public static final class Counter implements JsBeanHolder {

        private final JsBean bean = new JsBean(MODULE, "Counter").holder(this).oneObject();

        public int next() {
            return bean.call("next", Integer.class, new Object[0]);
        }

        @Override
        public JsBean micronautJsBean() {
            return bean;
        }
    }
}
