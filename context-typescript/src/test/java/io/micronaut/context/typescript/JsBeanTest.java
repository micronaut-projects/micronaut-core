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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The programming model of decision D3 as the generated type of a TypeScript class would use it: one Java object for
 * the bean, one JavaScript object for each event loop, and Java's asynchronous and blocking results as promises.
 */
class JsBeanTest {

    private static final int LOOPS = 4;
    private static final String MODULE = "/app/books.js";
    private static final String SOURCE = """
        let created = 0;
        export class BookService {
            constructor(repository, audit) {
                this.id = ++created;
                this.repository = repository;
                this.audit = audit;
                this.calls = 0;
            }
            count() {
                return ++this.calls;
            }
            object() {
                return { title: 'a JavaScript object' };
            }
            describe(other) {
                return other.title;
            }
            fail() {
                throw new TypeError('no such book');
            }
            // a stage of Java is awaited whichever call returned it
            async title(id) {
                const book = await this.repository.find(id);
                return book === null ? 'none' : book.title().toUpperCase();
            }
            async titleOrReason(id) {
                try {
                    return await this.title(id);
                } catch (e) {
                    return 'failed: ' + e.getMessage();
                }
            }
            // a publisher of one item is awaited
            async newest() {
                return await this.repository.newest();
            }
            async missing() {
                return await this.repository.missing();
            }
            // a publisher of many items is not: an async function that returns one returns the publisher
            async all() {
                return this.repository.all();
            }
            async titles(limit) {
                const titles = [];
                for await (const book of this.repository.all()) {
                    titles.push(book.title());
                    if (titles.length === limit) {
                        break;
                    }
                }
                return titles.join(',');
            }
            async *countdown(from) {
                try {
                    for (let i = from; i > 0; i--) {
                        this.audit.add('yield ' + i);
                        yield i;
                    }
                } finally {
                    this.audit.add('finished');
                }
            }
            // a blocking method of Java returns a promise
            async pages() {
                const books = await this.repository.findAllBlocking();
                return books.size() + ' books, ' + this.repository.name();
            }
            async titleOf(data) {
                return await this.repository.titleOf(data);
            }
            async plain() {
                return 1;
            }
            async bench(kind, n) {
                let last;
                for (let i = 0; i < n; i++) {
                    last = await (kind === 'promise' ? Promise.resolve(i) : this.repository[kind]());
                }
                return n;
            }
        }
        export const instances = () => created;
        """;

    private static final PolyglotValueConverter<Integer> INT = Value::asInt;
    private static final PolyglotValueConverter<String> STRING = Value::asString;
    private static final PolyglotValueConverter<Object> JAVA = value -> value.isNull() ? null : value.asHostObject();

    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;
    private final BookRepository repository = new BookRepository();
    private final List<String> audit = new CopyOnWriteArrayList<>();
    private JsBean bean;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        netty = new MultiThreadIoEventLoopGroup(LOOPS, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem().module(MODULE, SOURCE);
        long start = System.nanoTime();
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null);
        System.out.printf("[model] %d contexts created together in %d ms%n", group.size(), (System.nanoTime() - start) / 1_000_000);
        // what the generated type would hand over: the Java object, and the calls of its blocking methods
        JsBlockingMethods blocking = new JsBlockingMethods(repository, Map.of(
            "findAllBlocking", arguments -> new JsBlockingMethods.Prepared(repository::findAllBlocking, true),
            "blockingNoop", arguments -> new JsBlockingMethods.Prepared(repository::blockingNoop, true),
            "titleOf", arguments -> {
                Map<?, ?> data = JsBlockingMethods.argument(arguments[0], Map.class);
                return new JsBlockingMethods.Prepared(() -> repository.titleOf(data), true);
            }));
        bean = new JsBean(group, MODULE, "BookService", blocking, audit);
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void oneJavaScriptObjectForEachLoopCreatedOnTheFirstCallThere() throws Exception {
        JsEventLoop first = group.loops().get(0);
        assertEquals(List.of(0, 0, 0, 0), instancesByLoop());

        // a call on a loop creates the object of that loop and of no other
        assertEquals(1, first.submit(() -> bean.call("count", INT)).get());
        assertEquals(2, first.submit(() -> bean.call("count", INT)).get());
        assertEquals(List.of(1, 0, 0, 0), instancesByLoop());

        // warm-up creates the rest, and never a second object where there is one
        bean.warmUp().get();
        assertEquals(List.of(1, 1, 1, 1), instancesByLoop());

        // calls from a thread that is no event loop are carried to the loops in turn, and that thread waits
        List<Integer> counts = new ArrayList<>();
        for (int i = 0; i < 2 * LOOPS; i++) {
            counts.add(bean.call("count", INT));
        }
        assertEquals(List.of(3, 1, 1, 1, 4, 2, 2, 2), counts);

        // what JavaScript throws reaches the caller on either path
        assertTrue(assertThrows(RuntimeException.class, () -> bean.call("fail", STRING)).getMessage().contains("no such book"));
        ExecutionException onLoop = assertThrows(ExecutionException.class, () -> first.submit(() -> bean.call("fail", STRING)).get());
        assertTrue(onLoop.getCause().getMessage().contains("no such book"));
    }

    @Test
    void aJavaScriptObjectOfAnotherLoopIsRefusedAlsoWhileThatLoopIsIdle() throws Exception {
        JsEventLoop first = group.loops().get(0);
        JsEventLoop second = group.loops().get(1);
        Value foreign = first.submit(() -> bean.instance(first).invokeMember("object")).get();

        // on its own loop it is an argument like any other
        assertEquals("a JavaScript object", first.submit(() -> bean.call("describe", STRING, foreign)).get());

        // the first loop is idle, so GraalJS would let the second read it: refused here, so that it fails in a test too
        ExecutionException refused = assertThrows(ExecutionException.class, () -> second.submit(() -> bean.call("describe", STRING, foreign)).get());
        assertInstanceOf(IllegalArgumentException.class, refused.getCause());
        assertTrue(refused.getCause().getMessage().contains("does not leave its event loop"), refused.getCause().getMessage());
    }

    @Test
    void aPropertyTheObjectDoesNotHaveIsReadAsNothing() throws Exception {
        JsEventLoop first = group.loops().get(0);

        // an accessor the object lacks reads as undefined does in JavaScript, on the loop and from another thread
        assertNull(first.submit(() -> bean.call("get unknown", String.class, new Object[0])).get());
        assertNull(bean.call("get unknown", String.class, new Object[0]));
    }

    @Test
    void aStageOfJavaAndAPublisherOfOneItemAreAwaited() throws Exception {
        List<Thread> completedOn = new CopyOnWriteArrayList<>();

        // from a thread that is no event loop: the call is carried to a loop, and nothing waits
        assertEquals("DUNE", bean.callAsync("title", STRING, 7).whenComplete((title, failure) -> completedOn.add(Thread.currentThread())).get());
        assertEquals("none", bean.callAsync("title", STRING, 8).get());
        // The stage completes on the loop's thread. A callback that is added after it has completed runs on the
        // thread that adds it, which a busy machine makes possible here.
        Thread completed = completedOn.get(0);
        assertTrue(completed == Thread.currentThread() || completed.getName().contains("EventLoop") || completed.getName().contains("nio"), completed.getName());

        // a failed stage throws the Java exception itself at the await
        assertEquals("failed: book 13 is cursed", bean.callAsync("titleOrReason", STRING, 13).get());
        // and, not caught, comes out of the promise as the same exception
        ExecutionException failure = assertThrows(ExecutionException.class, () -> bean.callAsync("title", STRING, 13).get());
        assertSame(repository.cursed, failure.getCause());

        // a Mono is awaited for its item, and gives null when it completes without one
        assertEquals(new Book("Hyperion", 482), bean.callAsync("newest", JAVA).get());
        assertNull(bean.callAsync("missing", JAVA).get());
    }

    @Test
    void aPublisherOfManyItemsIsIteratedAndNotAwaited() throws Exception {
        // an async function that returns a Flux returns the Flux: a promise does not take its first item
        assertInstanceOf(Flux.class, bean.callAsync("all", JAVA).get());

        // for await requests one item for each turn of the loop, and leaving the loop cancels
        assertEquals("Dune,Emma", bean.callAsync("titles", STRING, 2).get());
        assertEquals(List.of(1L, 1L), repository.requests);
        assertTrue(repository.cancelled.await(5, TimeUnit.SECONDS));

        repository.requests.clear();
        assertEquals("Dune,Emma,Ulysses", bean.callAsync("titles", STRING, 10).get());
        // one item is asked for at a time, also when nothing ends the loop early
        assertTrue(repository.requests.size() >= 3 && repository.requests.stream().allMatch(n -> n == 1L), repository.requests.toString());
    }

    @Test
    void anAsyncGeneratorIsAPublisherThatRunsAsFarAsItIsAsked() throws Exception {
        Publisher<Integer> countdown = bean.callPublisher("countdown", INT, 3);
        // nothing runs until it is subscribed to
        assertEquals(List.of(), audit);

        LinkedBlockingQueue<Object> signals = new LinkedBlockingQueue<>();
        CompletableFuture<Subscription> subscribed = new CompletableFuture<>();
        countdown.subscribe(new Subscriber<>() {
            @Override
            public void onSubscribe(Subscription s) {
                subscribed.complete(s);
            }

            @Override
            public void onNext(Integer item) {
                signals.add(item);
            }

            @Override
            public void onError(Throwable t) {
                signals.add(t);
            }

            @Override
            public void onComplete() {
                signals.add("complete");
            }
        });
        Subscription subscription = subscribed.get(5, TimeUnit.SECONDS);
        assertEquals(List.of(), audit);

        subscription.request(1);
        assertEquals(3, signals.poll(5, TimeUnit.SECONDS));
        assertEquals(List.of("yield 3"), audit);
        subscription.request(1);
        assertEquals(2, signals.poll(5, TimeUnit.SECONDS));
        assertEquals(List.of("yield 3", "yield 2"), audit);

        // a cancellation lets the generator finish: its finally block runs
        subscription.cancel();
        for (int i = 0; i < 500 && !audit.contains("finished"); i++) {
            Thread.sleep(10);
        }
        assertEquals(List.of("yield 3", "yield 2", "finished"), audit);

        // each subscription runs the generator again
        assertEquals(List.of(3, 2, 1), Flux.from(bean.callPublisher("countdown", INT, 3)).collectList().block());
        assertEquals(List.of(2, 1), Flux.from(bean.callPublisher("countdown", INT, 2)).collectList().block());

        // a method that returns a promise is a publisher of its value, and one that fails a publisher that fails
        assertEquals(List.of("DUNE"), Flux.from(bean.callPublisher("title", STRING, 7)).collectList().block());
        assertSame(repository.cursed, assertThrows(IllegalStateException.class, () -> Flux.from(bean.callPublisher("title", STRING, 13)).blockLast()));
    }

    @Test
    void aBlockingMethodOfJavaReturnsAPromiseAndRunsOffTheLoop() throws Exception {
        JsEventLoop loop = group.loops().get(0);
        CompletableFuture<String> pages = loop.submit(() -> bean.callAsync("pages", STRING)).thenCompose(Function.identity());

        // the loop that made the blocking call keeps answering while Java blocks
        repository.blockingEntered.await();
        assertEquals(1, loop.submit(() -> bean.call("count", INT)).get(5, TimeUnit.SECONDS));
        assertFalse(pages.isDone());
        repository.blockingRelease.countDown();

        // a method that is not blocking is called as it is, through the same object
        assertEquals("3 books, the repository", pages.get(5, TimeUnit.SECONDS));
        assertTrue(repository.blockingThread.isVirtual());

        // an argument is copied out before the call leaves the loop: a plain object where the method takes a map
        Value object = loop.submit(() -> bean.instance(loop).invokeMember("object")).get();
        assertEquals("a JavaScript object", loop.submit(() -> bean.callAsync("titleOf", STRING, object)).thenCompose(Function.identity()).get(5, TimeUnit.SECONDS));

        // or refused, where it cannot be: a function
        Value function = loop.submit(() -> loop.context().eval("js", "(() => 'a function')")).get();
        ExecutionException refused = assertThrows(ExecutionException.class, () -> loop.submit(() -> bean.callAsync("titleOf", STRING, function)).thenCompose(Function.identity()).get());
        assertInstanceOf(IllegalArgumentException.class, refused.getCause());
        assertTrue(refused.getCause().getMessage().contains("A blocking method is given Java objects"), refused.getCause().getMessage());
    }

    @Test
    void aCompletionThatCallsJavaScriptAgainNeverStalls() throws Exception {
        // Sixteen chains on one loop, each starting its next call from the completion of the last, with nothing in
        // between that waits. A future completed inside the promise job that settled it lets such a chain re-enter
        // JavaScript from the job, and the chains then stall after a few thousand calls. Completed as a task of the
        // loop, they run until they have made the calls asked for. What is checked is that they keep going, however
        // fast the machine is: the test fails where no call completes for ten seconds.
        JsEventLoop loop = group.loops().get(0);
        long calls = 8_000;
        java.util.concurrent.atomic.AtomicLong completed = new java.util.concurrent.atomic.AtomicLong();
        List<CompletableFuture<Void>> chains = new ArrayList<>();
        long started = System.nanoTime();
        for (int i = 0; i < 16; i++) {
            CompletableFuture<Void> done = new CompletableFuture<>();
            chains.add(done);
            loop.execute(() -> chain(calls, completed, done));
        }
        CompletableFuture<Void> all = CompletableFuture.allOf(chains.toArray(CompletableFuture[]::new));
        long seen = -1;
        int idle = 0;
        while (!all.isDone()) {
            try {
                all.get(1, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                long now = completed.get();
                idle = now == seen ? idle + 1 : 0;
                seen = now;
                assertTrue(idle < 10, "the chains stalled after " + now + " calls");
            }
        }
        all.get();
        System.out.printf("[model] %,d calls of an async method in %d ms on one loop, each started from the completion of the last%n",
            completed.get(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        assertTrue(completed.get() >= calls, String.valueOf(completed.get()));
    }

    private void chain(long calls, java.util.concurrent.atomic.AtomicLong completed, CompletableFuture<Void> done) {
        if (completed.get() >= calls) {
            done.complete(null);
            return;
        }
        bean.callAsync("plain", INT).whenComplete((value, failure) -> {
            if (failure != null) {
                done.completeExceptionally(failure);
            } else {
                completed.incrementAndGet();
                chain(calls, completed, done);
            }
        });
    }

    @Test
    void measuresWhatAnAwaitCosts() throws Exception {
        JsEventLoop loop = group.loops().get(0);
        repository.blockingRelease.countDown();
        int warmup = 100_000;
        int calls = 100_000;
        for (String kind : List.of("promise", "completed", "plain", "one", "blockingNoop")) {
            int scale = "blockingNoop".equals(kind) ? 10 : 1;
            loop.submit(() -> bean.callAsync("bench", INT, kind, warmup / scale)).thenCompose(Function.identity()).get();
            long start = System.nanoTime();
            loop.submit(() -> bean.callAsync("bench", INT, kind, calls / scale)).thenCompose(Function.identity()).get();
            System.out.printf("[model] await %-12s %6d ns%n", kind, (System.nanoTime() - start) / (calls / scale));
        }
    }

    private List<Integer> instancesByLoop() throws Exception {
        List<Integer> instances = new ArrayList<>();
        for (JsEventLoop loop : group.loops()) {
            instances.add(loop.submit(() -> loop.importModule(MODULE).getMember("instances").execute().asInt()).get());
        }
        return instances;
    }

    public record Book(String title, int pages) {
    }

    /** A Java bean a TypeScript class is injected with. */
    public static final class BookRepository {
        final IllegalStateException cursed = new IllegalStateException("book 13 is cursed");
        final List<Long> requests = new CopyOnWriteArrayList<>();
        final CountDownLatch cancelled = new CountDownLatch(1);
        final CountDownLatch blockingEntered = new CountDownLatch(1);
        final CountDownLatch blockingRelease = new CountDownLatch(1);
        volatile Thread blockingThread;
        private final List<Book> books = List.of(new Book("Dune", 612), new Book("Emma", 474), new Book("Ulysses", 730));
        private final CompletableFuture<Book> completed = CompletableFuture.completedFuture(books.get(0));
        private final Mono<Book> one = Mono.just(books.get(0));

        public CompletableFuture<Book> find(int id) {
            return CompletableFuture.supplyAsync(() -> {
                if (id == 13) {
                    throw cursed;
                }
                return id == 7 ? books.get(0) : null;
            }, CompletableFuture.delayedExecutor(2, TimeUnit.MILLISECONDS));
        }

        public Mono<Book> newest() {
            return Mono.just(new Book("Hyperion", 482));
        }

        public Mono<Book> missing() {
            return Mono.empty();
        }

        public Flux<Book> all() {
            return Flux.fromIterable(books).doOnRequest(requests::add).doOnCancel(cancelled::countDown);
        }

        public List<Book> findAllBlocking() throws InterruptedException {
            blockingThread = Thread.currentThread();
            blockingEntered.countDown();
            blockingRelease.await();
            return books;
        }

        public String titleOf(Map<?, ?> data) {
            return String.valueOf(data.get("title"));
        }

        public String name() {
            return "the repository";
        }

        // for the measurement
        public CompletableFuture<Book> completed() {
            return completed;
        }

        public Mono<Book> one() {
            return one;
        }

        public Book plain() {
            return books.get(0);
        }

        public int blockingNoop() {
            return 1;
        }
    }
}
