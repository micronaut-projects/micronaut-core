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

import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.util.concurrent.EventExecutor;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import io.micronaut.context.polyglot.TargetTypeMapping;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 0, spike S2 of the TypeScript feasibility study: does the model of one JavaScript context per event loop hold
 * up? The module under test is {@code books/books.js}, what TypeScript 7.1 emitted for {@code books/books.ts}.
 */
class JsRuntimeSpikeTest {

    private static final String MODULE = "/app/books.js";

    private Engine engine;
    private EventLoopGroup group;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        group = new MultiThreadIoEventLoopGroup(4, NioIoHandler.newFactory());
    }

    @AfterEach
    void stop() throws Exception {
        group.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void loadsAnEmittedModuleThroughSyntheticJavaModules() throws Exception {
        JsEventLoop loop = JsEventLoop.create(engine, group.next(), modules());
        List<String> exports = loop.submit(() -> List.copyOf(loop.importModule(MODULE).getMemberKeys())).get();
        assertTrue(exports.containsAll(List.of("BookService", "BookController", "servedCount")), exports.toString());
        // The decorators did nothing: the classes are the plain classes the module declared
        assertEquals("BookService", loop.submit(() -> loop.importModule(MODULE).getMember("BookService").getMember("name").asString()).get());
        loop.close();
    }

    @Test
    void callsTypeScriptThroughAStubAndBridgesPromises() throws Exception {
        JsEventLoop loop = JsEventLoop.create(engine, group.next(), modules());
        Thread loopThread = loop.submit(Thread::currentThread).get();
        List<Thread> completionThreads = new ArrayList<>();
        // The repository is Java, and answers from another thread a little later
        IntFunction<CompletionStage<Book>> repository = id -> CompletableFuture.supplyAsync(() -> {
            if (id == 13) {
                throw new IllegalStateException("book 13 is cursed");
            }
            return id == 7 ? new Book("Dune", 612) : null;
        }, CompletableFuture.delayedExecutor(5, TimeUnit.MILLISECONDS));

        BookServiceStub service = loop.submit(() -> BookServiceStub.create(loop, repository)).get();

        // A method that returns what the Java repository returned
        Book book = onLoop(loop, () -> service.find(7).whenComplete((b, e) -> completionThreads.add(Thread.currentThread())));
        assertEquals(new Book("Dune", 612), book);
        assertNull(onLoop(loop, () -> service.find(8)));

        // An async method that awaits the Java repository and reads the book as a JavaScript object
        assertEquals("DUNE", onLoop(loop, () -> service.title(7).whenComplete((t, e) -> completionThreads.add(Thread.currentThread()))));
        assertEquals("none", onLoop(loop, () -> service.title(8)));
        assertEquals(List.of("title 7", "title 8"), loop.submit(service::audit).get());

        // A Java failure rejects the promise, and the rejection comes back as a failure
        ExecutionException failure = assertThrows(ExecutionException.class, () -> onLoop(loop, () -> service.title(13)));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertTrue(failure.getCause().getMessage().contains("book 13 is cursed"), failure.getCause().getMessage());

        // A timer and a Java type imported from a java: module
        long start = System.nanoTime();
        assertEquals("DUNE", onLoop(loop, () -> service.slowTitle(7, Duration.ofMillis(40))));
        assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(40));

        // Every completion happened on the loop's thread, although the repository answered elsewhere
        assertEquals(List.of(loopThread, loopThread), completionThreads);
        loop.close();
    }

    @Test
    void convertsAJavaScriptObjectToTheJavaTypeAMethodDeclares() throws Exception {
        JsModuleFileSystem modules = new JsModuleFileSystem().module("/app/shelf.js", """
            export const describe = (shelf) => shelf.describe({ title: "Dune", pages: 612 });
            """);
        Shelf shelf = new Shelf();

        // a mapping tells the host access how an object of JavaScript becomes the Java type
        TargetTypeMapping<Book> mapping = new TargetTypeMapping<>() {
            @Override
            public Class<Book> targetType() {
                return Book.class;
            }

            @Override
            public Book convert(Value value) {
                return new Book(value.getMember("title").asString(), value.getMember("pages").asInt());
            }
        };
        // the contexts of an engine share one host access, so the loops with the mapping get an engine of their own
        try (Engine mappedEngine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build()) {
            HostAccess hostAccess = JsEventLoop.hostAccess(List.of(mapping));
            JsEventLoop mapped = JsEventLoop.create(mappedEngine, group.next(), modules, hostAccess);
            JsEventLoop second = JsEventLoop.create(mappedEngine, group.next(), modules, hostAccess);
            for (JsEventLoop loop : List.of(mapped, second)) {
                assertEquals("Dune (612)", loop.submit(() -> loop.importModule("/app/shelf.js").getMember("describe").execute(shelf).asString()).get(10, TimeUnit.SECONDS));
                loop.close();
            }
        }

        // without it the object does not convert
        JsEventLoop plain = JsEventLoop.create(engine, group.next(), modules);
        ExecutionException failure = assertThrows(ExecutionException.class,
            () -> plain.submit(() -> plain.importModule("/app/shelf.js").getMember("describe").execute(shelf).asString()).get(10, TimeUnit.SECONDS));
        assertTrue(String.valueOf(failure.getCause().getMessage()).contains("describe"), failure.getCause().getMessage());
        plain.close();
    }

    /** A Java object a JavaScript function is handed. */
    public static final class Shelf {
        public String describe(Book book) {
            return book.title() + " (" + book.pages() + ")";
        }
    }

    @Test
    void runsAnAnnotationDeclaredInTypeScript() throws Exception {
        // what the compiler emits for an annotation declared by a call and one declared by a class, applied as they
        // are and called with members
        JsModuleFileSystem modules = new JsModuleFileSystem().module("/app/cars.js", """
            import { Qualifier } from "java:jakarta.inject";
            import { annotation } from "micronaut";
            const Fast = annotation(Qualifier);
            let CylindersMembers = class CylindersMembers {
                description;
            };
            Qualifier(CylindersMembers.prototype, "description", void 0);
            CylindersMembers = Qualifier(CylindersMembers) || CylindersMembers;
            const Cylinders = annotation(CylindersMembers);
            class Engine {
            }
            export const applied = [Fast(Engine), Fast()(Engine), Cylinders({ value: 8 })(Engine), Fast(Engine.prototype, "start", {})]
                .every(result => result === undefined);
            """);
        modules.javaModule("jakarta.inject").annotation("Qualifier");
        JsEventLoop loop = JsEventLoop.create(engine, group.next(), modules);
        assertTrue(loop.submit(() -> loop.importModule("/app/cars.js").getMember("applied").asBoolean()).get(10, TimeUnit.SECONDS));
        loop.close();
    }

    @Test
    void ordersMicrotasksImmediatesAndTimers() throws Exception {
        JsEventLoop loop = JsEventLoop.create(engine, group.next(), modules());
        loop.submit(() -> loop.context().eval("js", """
            globalThis.order = [];
            setTimeout(() => order.push("timeout 20"), 20);
            setTimeout((a, b) => order.push("timeout 0 " + a + b), 0, "x", "y");
            setImmediate(() => order.push("immediate"));
            queueMicrotask(() => order.push("microtask"));
            Promise.resolve().then(() => order.push("promise"));
            let ticks = 0;
            const interval = setInterval(() => {
                order.push("tick " + (++ticks));
                if (ticks === 3) clearInterval(interval);
            }, 5);
            clearTimeout(setTimeout(() => order.push("cancelled"), 1));
            order.push("sync");
            """)).get();
        Thread.sleep(150);
        List<String> order = loop.submit(() -> {
            Value array = loop.context().getBindings("js").getMember("order");
            List<String> copy = new ArrayList<>();
            for (long i = 0; i < array.getArraySize(); i++) {
                copy.add(array.getArrayElement(i).asString());
            }
            return copy;
        }).get();
        System.out.println("event loop order: " + order);
        // Promise jobs drain when the call from Java returns, before any other task of the loop
        assertEquals(List.of("sync", "microtask", "promise", "immediate", "timeout 0 xy"), order.subList(0, 5));
        assertTrue(order.containsAll(List.of("tick 1", "tick 2", "tick 3", "timeout 20")), order.toString());
        assertFalse(order.contains("tick 4"));
        assertFalse(order.contains("cancelled"));
        loop.close();
    }

    @Test
    void givesEveryEventLoopItsOwnContext() throws Exception {
        JsModuleFileSystem modules = modules();
        List<JsEventLoop> loops = new ArrayList<>();
        List<BookControllerStub> controllers = new ArrayList<>();
        List<Long> startMillis = new ArrayList<>();
        for (EventExecutor executor : group) {
            long start = System.nanoTime();
            JsEventLoop loop = JsEventLoop.create(engine, (EventLoop) executor, modules);
            controllers.add(loop.submit(() -> BookControllerStub.create(loop, id -> CompletableFuture.completedFuture(new Book("Dune", 612)))).get());
            startMillis.add((System.nanoTime() - start) / 1_000_000);
            loops.add(loop);
        }
        System.out.println("context creation and first import per loop, ms: " + startMillis);
        assertEquals(4, loops.size());

        // The loops serve at the same time, each a different number of requests
        List<CompletableFuture<?>> pending = new ArrayList<>();
        for (int i = 0; i < loops.size(); i++) {
            JsEventLoop loop = loops.get(i);
            BookControllerStub controller = controllers.get(i);
            for (int request = 0; request <= i; request++) {
                pending.add(loop.submit(() -> controller.show(7)).thenCompose(future -> future));
            }
        }
        CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);

        // Module state is per context: a "singleton" of the application exists once per event loop
        List<Integer> served = new ArrayList<>();
        for (int i = 0; i < loops.size(); i++) {
            JsEventLoop loop = loops.get(i);
            served.add(loop.submit(() -> loop.importModule(MODULE).getMember("servedCount").execute().asInt()).get());
        }
        assertEquals(List.of(1, 2, 3, 4), served);

        // The rule that forces the model: a second thread is refused while the loop is inside the context
        JsEventLoop first = loops.get(0);
        CompletableFuture<?> busy = first.submit(() -> first.context().eval("js", "const until = Date.now() + 300; while (Date.now() < until) {}"));
        Thread.sleep(50);
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> first.context().eval("js", "1 + 1"));
        System.out.println("second thread refused: " + refused.getMessage());
        busy.get();
        // and the loop's own guard says so before the engine has to
        assertThrows(IllegalStateException.class, () -> first.importModule(MODULE));

        for (JsEventLoop loop : loops) {
            loop.close();
        }
    }

    @Test
    void measuresHowIsolatedContextsScale() throws Exception {
        int[] loopCounts = {1, 2, 4, 8};
        System.out.printf("processors %d, max heap %d MB%n", Runtime.getRuntime().availableProcessors(), Runtime.getRuntime().maxMemory() >> 20);
        // "shared": the contexts of all loops share one engine, and with it the compiled code.
        // "separate": every loop has an engine of its own, which compiles its own code for its one context.
        for (String engines : List.of("shared", "separate")) {
            EventLoopGroup loops = new MultiThreadIoEventLoopGroup(8, NioIoHandler.newFactory());
            List<Engine> created = new ArrayList<>();
            List<JsEventLoop> contexts = new ArrayList<>();
            List<BookControllerStub> controllers = new ArrayList<>();
            JsModuleFileSystem modules = modules();
            long heapBefore = usedHeapAfterGc();
            long start = System.nanoTime();
            for (EventExecutor executor : loops) {
                Engine loopEngine = engine;
                if (engines.equals("separate")) {
                    loopEngine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
                    created.add(loopEngine);
                }
                JsEventLoop loop = JsEventLoop.create(loopEngine, (EventLoop) executor, modules);
                controllers.add(loop.submit(() -> BookControllerStub.create(loop, id -> CompletableFuture.completedFuture(new Book("Dune", 612)))).get());
                contexts.add(loop);
            }
            long startMillis = (System.nanoTime() - start) / 1_000_000;
            long heapPerContext = (usedHeapAfterGc() - heapBefore) / contexts.size();
            System.out.printf("%s engine(s) %s: 8 contexts with the application loaded in %d ms, %d KB of heap per context%n",
                engine.getImplementationName(), engines, startMillis, heapPerContext >> 10);
            for (int loopCount : loopCounts) {
                List<JsEventLoop> active = contexts.subList(0, loopCount);
                long first = drive(active, controllers, Duration.ofSeconds(1));
                drive(active, controllers, Duration.ofSeconds(4));
                long gcBefore = gcMillis();
                long warm = drive(active, controllers, Duration.ofSeconds(4)) / 4;
                System.out.printf("%s engine(s) %s, %d loop(s): first second %,d calls/s, warm %,d calls/s (%,d per loop), %d ms of 4000 in GC%n",
                    engine.getImplementationName(), engines, loopCount, first, warm, warm / loopCount, gcMillis() - gcBefore);
                assertTrue(warm > 0);
            }
            for (JsEventLoop loop : contexts) {
                loop.close();
            }
            for (Engine loopEngine : created) {
                loopEngine.close();
            }
            loops.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        }
    }

    private static long usedHeapAfterGc() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(50);
        }
        return java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    /**
     * Keeps sixteen calls of the async controller method in flight on every loop: each call goes from Java into
     * JavaScript, awaits a Java stage through a promise, and completes a Java future.
     *
     * @return The number of calls completed
     */
    private static long drive(List<JsEventLoop> loops, List<BookControllerStub> controllers, Duration duration) throws Exception {
        long deadline = System.nanoTime() + duration.toNanos();
        AtomicLong completed = new AtomicLong();
        List<CompletableFuture<Void>> chains = new ArrayList<>();
        for (int i = 0; i < loops.size(); i++) {
            JsEventLoop loop = loops.get(i);
            BookControllerStub controller = controllers.get(i);
            for (int chain = 0; chain < 16; chain++) {
                CompletableFuture<Void> done = new CompletableFuture<>();
                chains.add(done);
                loop.execute(() -> next(controller, deadline, completed, done));
            }
        }
        CompletableFuture.allOf(chains.toArray(CompletableFuture[]::new)).get(duration.toSeconds() + 30, TimeUnit.SECONDS);
        return completed.get();
    }

    private static void next(BookControllerStub controller, long deadline, AtomicLong completed, CompletableFuture<Void> done) {
        if (System.nanoTime() >= deadline) {
            done.complete(null);
            return;
        }
        controller.title(7).whenComplete((title, failure) -> {
            if (failure != null) {
                done.completeExceptionally(failure);
            } else {
                completed.incrementAndGet();
                next(controller, deadline, completed, done);
            }
        });
    }

    private static long gcMillis() {
        return java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(java.lang.management.GarbageCollectorMXBean::getCollectionTime).sum();
    }

    /** Starts a call on the loop and waits for what it eventually produces. */
    private static <T> T onLoop(JsEventLoop loop, java.util.function.Supplier<CompletableFuture<T>> call) throws Exception {
        return loop.submit(call).thenCompose(future -> future).get(10, TimeUnit.SECONDS);
    }

    /** What the build would put in the application: the emitted modules and a manifest of its Java imports. */
    static JsModuleFileSystem modules() {
        JsModuleFileSystem modules = new JsModuleFileSystem().module(MODULE, resource("books/books.js"));
        // the module applies Singleton and PathVariable as they are and calls Named, Controller and Get
        modules.javaModule("jakarta.inject").annotation("Singleton").annotation("Named");
        modules.javaModule("io.micronaut.http.annotation").annotation("Controller").annotation("Get").annotation("PathVariable");
        modules.javaModule("java.time").type("Duration");
        return modules;
    }

    private static String resource(String name) {
        try (InputStream stream = Objects.requireNonNull(JsRuntimeSpikeTest.class.getResourceAsStream(name), name)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    record Book(String title, int pages) {
    }

    /**
     * What a generated facade would be for a Java bean injected into TypeScript: the members the TypeScript interface
     * declares, with a Java stage turned into a promise and a Java record into an object with properties.
     */
    record BookRepositoryFacade(JsEventLoop loop, IntFunction<CompletionStage<Book>> repository) implements ProxyObject {
        @Override
        public Object getMember(String key) {
            if (!"findById".equals(key)) {
                return null;
            }
            return (ProxyExecutable) arguments -> loop.toPromise(repository.apply(arguments[0].asInt())
                .thenApply(book -> book == null ? null : ProxyObject.fromMap(Map.of("title", book.title(), "pages", book.pages()))));
        }

        @Override
        public Object getMemberKeys() {
            return new String[] {"findById"};
        }

        @Override
        public boolean hasMember(String key) {
            return "findById".equals(key);
        }

        @Override
        public void putMember(String key, Value value) {
            throw new UnsupportedOperationException();
        }
    }

    /** What a generated stub would be for the TypeScript class BookService: its methods, with Java types. */
    record BookServiceStub(JsEventLoop loop, Value target, Value auditLog) {
        static BookServiceStub create(JsEventLoop loop, IntFunction<CompletionStage<Book>> repository) {
            return create(loop, repository, loop.context().eval("js", "[]"));
        }

        static BookServiceStub create(JsEventLoop loop, IntFunction<CompletionStage<Book>> repository, Value audit) {
            Value service = loop.importModule(MODULE).getMember("BookService").newInstance(new BookRepositoryFacade(loop, repository), audit);
            return new BookServiceStub(loop, service, audit);
        }

        CompletableFuture<Book> find(int id) {
            return loop.toCompletableFuture(target.invokeMember("find", id), BookServiceStub::toBook);
        }

        CompletableFuture<String> title(int id) {
            return loop.toCompletableFuture(target.invokeMember("title", id), Value::asString);
        }

        CompletableFuture<String> slowTitle(int id, Duration delay) {
            return loop.toCompletableFuture(target.invokeMember("slowTitle", id, delay), Value::asString);
        }

        List<String> audit() {
            List<String> entries = new ArrayList<>();
            for (long i = 0; i < auditLog.getArraySize(); i++) {
                entries.add(auditLog.getArrayElement(i).asString());
            }
            return entries;
        }

        static Book toBook(Value value) {
            return value.isNull() ? null : new Book(value.getMember("title").asString(), value.getMember("pages").asInt());
        }
    }

    record BookControllerStub(JsEventLoop loop, Value target) {
        static BookControllerStub create(JsEventLoop loop, IntFunction<CompletionStage<Book>> repository) {
            // an audit log that keeps nothing, so that a long run measures calls and not a growing array
            BookServiceStub service = BookServiceStub.create(loop, repository, loop.context().eval("js", "({ push() {} })"));
            return new BookControllerStub(loop, loop.importModule(MODULE).getMember("BookController").newInstance(service.target()));
        }

        CompletableFuture<Book> show(int id) {
            return loop.toCompletableFuture(target.invokeMember("show", id), BookServiceStub::toBook);
        }

        CompletableFuture<String> title(int id) {
            return loop.toCompletableFuture(target.invokeMember("title", id), Value::asString);
        }
    }
}
