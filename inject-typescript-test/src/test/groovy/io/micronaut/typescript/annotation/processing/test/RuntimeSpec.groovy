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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.http.netty.channel.EventLoopGroupRegistry
import io.micronaut.context.typescript.JsEventLoop
import io.micronaut.typescript.annotation.processing.test.fixture.Creations
import io.netty.util.concurrent.EventExecutor
import io.micronaut.typescript.annotation.processing.test.fixture.LedgerInterceptor
import io.micronaut.typescript.annotation.processing.test.fixture.RateStore
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.util.concurrent.PollingConditions

import io.micronaut.inject.qualifiers.Qualifiers

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * From a TypeScript source to a call: the source is compiled, the Java types generated for its classes are beans of a
 * context, and their methods run the JavaScript the compiler emitted, on two event loops.
 */
class RuntimeSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Singleton } from "java:jakarta.inject";
import type { BeanContext } from "java:io.micronaut.context";
import type { int } from "micronaut";

@Singleton
export class Greeter {
    private count = 0;

    greet(name: string): string {
        return `Hello ${name}`;
    }

    next(): int {
        return ++this.count;
    }

    isLong(name: string): boolean {
        return name.length > 3;
    }

    half(value: int): number {
        return value / 2;
    }

    reset(): void {
        this.count = 0;
    }

    missing(): string | null {
        return null;
    }

    fail(): string {
        throw new RangeError("no greeting");
    }

    async later(name: string): Promise<string> {
        return this.greet(name) + "!";
    }

    async *spell(word: string): AsyncGenerator<string> {
        for (const letter of word) {
            yield letter;
        }
    }
}

@Singleton
export class Welcome {
    constructor(private readonly greeter: Greeter, private readonly context: BeanContext) {
    }

    welcome(name: string): string {
        return this.greeter.greet(name) + ", welcome. Running: " + this.context.isRunning();
    }

    count(): int {
        return this.greeter.next();
    }
}
'''

    @AutoCleanup
    ApplicationContext context

    def setup() {
        context = buildContext(SOURCE)
    }

    void "a method of a TypeScript bean is called from Java and returns what the Java method declares"() {
        given:
        def greeter = getBean(context, "app.Greeter")

        expect:
        greeter.greet("Fred") == "Hello Fred"
        greeter.isLong("Fred")
        !greeter.isLong("Al")
        greeter.half(5) == 2.5d
        greeter.missing() == null

        when:
        greeter.fail()

        then:
        def e = thrown(RuntimeException)
        e.message.contains("no greeting")
    }

    void "the state of a TypeScript bean is the state of the event loop a call runs on"() {
        given:
        def greeter = getBean(context, "app.Greeter")

        expect: "calls from this thread are carried to the two loops in turn, and each has its own object"
        (1..4).collect { greeter.next() }.sort() == [1, 1, 2, 2]

        when: "one loop is reset"
        eventLoops(context).loops().get(0).submit { greeter.reset() }.get(5, TimeUnit.SECONDS)

        then: "the other is not"
        eventLoops(context).loops().collect { loop -> loop.submit { greeter.next() }.get(5, TimeUnit.SECONDS) } == [1, 3]
    }

    void "a bean marked to have one object keeps one state, whichever loop calls"() {
        given:
        ApplicationContext other = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { OneObject } from "java:io.micronaut.context.typescript";
import type { int } from "micronaut";

@Singleton
@OneObject
export class Counter {
    private count = 0;

    next(): int {
        return ++this.count;
    }
}

@Singleton
export class User {
    constructor(private readonly counter: Counter) {
    }

    next(): int {
        return this.counter.next();
    }
}
''')
        def counter = getBean(other, "app.Counter")
        def user = getBean(other, "app.User")
        def loops = eventLoops(other).loops()

        expect: "calls from this thread reach the one object"
        (1..4).collect { counter.next() } == [1, 2, 3, 4]

        and: "so do calls from each loop, directly and through a bean that holds it"
        loops.collect { loop -> loop.submit { counter.next() }.get(5, TimeUnit.SECONDS) } == [5, 6]
        loops.collect { loop -> loop.submit { user.next() }.get(5, TimeUnit.SECONDS) } == [7, 8]

        and: "the build calls the run time for it"
        buildStubSources("app", '''\
import { Singleton } from "java:jakarta.inject";
import { OneObject } from "java:io.micronaut.context.typescript";

@Singleton
@OneObject
export class Counter {
}
''')["app.Counter"].contains(".oneObject()")

        cleanup:
        other?.close()
    }

    void "a bean with one object is given what another loop created, and reads it there"() {
        given:
        ApplicationContext other = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { OneObject } from "java:io.micronaut.context.typescript";

export class Note {
    message = "noted";

    shout(): string {
        return this.message.toUpperCase();
    }
}

@Singleton
@OneObject
export class Inbox {
    private readonly seen: string[] = [];

    receive(note: Note): string {
        this.seen.push(note.message + " " + note.shout());
        return this.seen.join(", ");
    }
}

@Singleton
export class Sender {
    constructor(private readonly inbox: Inbox) {
    }

    send(): string {
        return this.inbox.receive(new Note());
    }
}
''')
        def sender = getBean(other, "app.Sender")
        def loops = eventLoops(other).loops()

        expect: "each loop creates a note and hands it to the one inbox, which reads the field and calls the method on the note's loop"
        loops.collect { loop -> loop.submit { sender.send() }.get(5, TimeUnit.SECONDS) } == ["noted NOTED", "noted NOTED, noted NOTED"]

        cleanup:
        other?.close()
    }

    void "a TypeScript bean is created with the TypeScript and Java beans its constructor takes"() {
        given:
        def greeter = getBean(context, "app.Greeter")
        def welcome = getBean(context, "app.Welcome")
        def loop = eventLoops(context).loops().get(1)

        expect: "the Java bean is the one of the context"
        welcome.welcome("Fred") == "Hello Fred, welcome. Running: true"

        and: "on a loop the two TypeScript beans are the objects of that loop, calling each other directly"
        loop.submit { [greeter.next(), welcome.count(), greeter.next()] }.get(5, TimeUnit.SECONDS) == [1, 2, 3]
    }

    void "an async method is a stage and an async generator a publisher"() {
        given:
        def greeter = getBean(context, "app.Greeter")

        expect:
        greeter.later("Fred").toCompletableFuture().get(5, TimeUnit.SECONDS) == "Hello Fred!"
        Flux.from(greeter.spell("abc")).collectList().block() == ["a", "b", "c"]
    }

    void "the Java type of a TypeScript class calls the runtime"() {
        when:
        def stubs = buildStubSources("app", SOURCE)

        then:
        stubs["app.Greeter"].contains('new io.micronaut.context.typescript.JsBean("/app/source.js", "Greeter", new Object[]{})')
        stubs["app.Greeter"].contains('this.micronautJsBean.call("greet", java.lang.String.class, new Object[]{name})')
        stubs["app.Greeter"].contains('this.micronautJsBean.callAsync("later", java.lang.String.class, new Object[]{name})')
        stubs["app.Greeter"].contains('this.micronautJsBean.callPublisher("spell", java.lang.String.class, new Object[]{word})')
        // the context is given as a view of it: a bean it hands out is the object of the loop that asks
        stubs["app.Welcome"].contains('new io.micronaut.context.typescript.JsBean("/app/source.js", "Welcome", new Object[]{greeter,JsBlockingMethods.of(context).returning("getBean")')
    }

    void "each application runs its own JavaScript"() {
        given:
        ApplicationContext other = buildContext(SOURCE)

        expect: "nothing is shared through a static: the loops, and with them the state, belong to a context"
        !eventLoops(other).is(eventLoops(context))
        eventLoops(other).size() == 2
        (1..4).collect { getBean(other, "app.Greeter").next() } == [1, 1, 2, 2]
        (1..2).collect { getBean(context, "app.Greeter").next() } == [1, 1]

        cleanup:
        other.close()
    }

    void "an event loop creates the object of a bean when it is first called there, or ahead of that when asked to"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import type { Creations } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Counted {
    constructor(creations: Creations) {
        creations.created();
    }

    ping(): string {
        return "pong";
    }
}
'''
        Creations lazily = new Creations()
        ApplicationContext lazy = buildContext(source)
        lazy.registerSingleton(Creations, lazily)
        Creations ahead = new Creations()
        ApplicationContext warm = buildContext(source, ["micronaut.typescript.warm-up": true])
        warm.registerSingleton(Creations, ahead)

        when:
        def counted = getBean(lazy, "app.Counted")

        then: "the bean exists in Java, and in JavaScript nowhere yet"
        lazily.count() == 0

        when:
        counted.ping()

        then:
        lazily.count() == 1

        when:
        getBean(warm, "app.Counted")

        then: "both loops create theirs without a call, and nothing waits for them"
        new PollingConditions(timeout: 5).eventually {
            assert ahead.count() == 2
        }

        cleanup:
        lazy.close()
        warm.close()
    }

    void "with the Netty server TypeScript runs on the event loops that serve requests"() {
        given:
        ApplicationContext served = buildContext(SOURCE, ["micronaut.netty.event-loops.default.num-threads": 3], true)
        List<EventExecutor> serverLoops = served.getBean(EventLoopGroupRegistry).defaultEventLoopGroup.collect()
        def greeter = getBean(served, "app.Greeter")

        expect: "a JavaScript context for each loop of the server, and none of its own"
        serverLoops.size() == 3
        eventLoops(served).size() == 3

        and: "a call made on a server loop runs there, on that loop's own object"
        serverLoops.collect { EventExecutor loop ->
            loop.submit({ [greeter.next(), eventLoops(served).current()?.index()] } as Callable).get(5, TimeUnit.SECONDS)
        } == [[1, 0], [1, 1], [1, 2]]
        serverLoops.collect { EventExecutor loop ->
            loop.submit({ greeter.next() } as Callable).get(5, TimeUnit.SECONDS)
        } == [2, 2, 2]

        cleanup:
        served.close()
    }

    void "a method marked for every loop runs on the object of each"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { EveryLoop } from "java:io.micronaut.context.typescript";
import type { int } from "micronaut";

@Singleton
export class Rates {
    private readonly rates = new Map<string, number>();

    rate(sku: string): number {
        let rate = this.rates.get(sku);
        if (rate === undefined) {
            rate = sku.length * 1.5;
            this.rates.set(sku, rate);
        }
        return rate;
    }

    cached(): int {
        return this.rates.size;
    }

    @EveryLoop
    forget(sku: string): void {
        this.rates.delete(sku);
    }

    @EveryLoop
    async forgetAll(): Promise<void> {
        await Promise.resolve();
        this.rates.clear();
    }
}
'''
        ApplicationContext cached = buildContext(source)
        def rates = getBean(cached, "app.Rates")
        def loops = eventLoops(cached).loops()
        Closure<List<Integer>> sizes = { loops.collect { loop -> loop.submit { rates.cached() }.get(5, TimeUnit.SECONDS) } }
        Closure fill = { loops.each { loop -> loop.submit { rates.rate("abcd") }.get(5, TimeUnit.SECONDS) } }

        when: "every loop has cached the rate for itself"
        fill()

        then:
        sizes() == [1, 1]

        when: "a thread that is no event loop calls the method"
        rates.forget("abcd")

        then: "it comes back when every loop has run it"
        sizes() == [0, 0]

        when: "an event loop calls it"
        fill()
        int own = loops[0].submit {
            rates.forget("abcd")
            rates.cached()
        }.get(5, TimeUnit.SECONDS)

        then: "its own object is done at once, and it does not wait for the other loop"
        own == 0
        new PollingConditions(timeout: 5).eventually {
            assert sizes() == [0, 0]
        }

        when: "the method is async"
        fill()
        rates.forgetAll().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "the stage completes when every loop has finished"
        sizes() == [0, 0]

        when:
        String stub = buildStubSources("app", source)["app.Rates"]

        then:
        stub.contains('this.micronautJsBean.callOnEveryLoop("forget", new Object[]{sku});')
        stub.contains('this.micronautJsBean.callOnEveryLoopAsync("forgetAll", new Object[]{})')
        stub.contains('this.micronautJsBean.call("rate", double.class, new Object[]{sku})')

        cleanup:
        cached.close()
    }

    void "a method marked to run on an executor runs in a worker context of it"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { BlockingWork } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Singleton
export class Reports {
    private calls: int = 0;

    @ExecuteOn(TaskExecutors.IO)
    slow(): string {
        BlockingWork.sleep(20);
        return BlockingWork.thread();
    }

    @ExecuteOn(TaskExecutors.IO)
    count(): int {
        return ++this.calls;
    }

    quick(): string {
        return BlockingWork.thread();
    }
}

@ExecuteOn(TaskExecutors.BLOCKING)
export class Archive {
    read(): string {
        return BlockingWork.thread();
    }

    @ExecuteOn(TaskExecutors.IO)
    write(): string {
        return BlockingWork.thread();
    }
}

@Singleton
@ExecuteOn("scheduled")
export class ColdArchive extends Archive {
    restore(): string {
        return BlockingWork.thread();
    }

    static where(): string {
        return BlockingWork.thread();
    }
}
'''
        ApplicationContext workers = buildContext(source, ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2, "micronaut.typescript.workers": 2], true)
        def reports = getBean(workers, "app.Reports")
        ExecutorService io = workers.getBean(ExecutorService, Qualifiers.byName("io"))
        Closure onIo = { Closure call -> io.submit(call as Callable).get(20, TimeUnit.SECONDS) }

        when: "a thread of the executor calls the method, as the server calls a route"
        List<String> names = onIo { [Thread.currentThread().name, reports.slow()] }

        then: "that thread runs it"
        names[0] == names[1]

        and: "a method that is not marked is carried to an event loop from the same thread"
        onIo { reports.quick() } != onIo { Thread.currentThread().name }
        eventLoops(workers).loops().collect { loop -> loop.submit { Thread.currentThread().name }.get(5, TimeUnit.SECONDS) }.contains(onIo { reports.quick() })

        and: "the worker has an object of the bean, which is not the object of an event loop"
        onIo { reports.count() } == 1
        onIo { reports.count() } == 2
        eventLoops(workers).first().submit { reports.count() }.get(5, TimeUnit.SECONDS) == 1

        and: "an event loop that calls the method runs it itself, as Java runs a method where it is called"
        eventLoops(workers).first().submit { [Thread.currentThread().name, reports.slow()] }.get(5, TimeUnit.SECONDS).unique().size() == 1

        when:
        Map<String, String> stubs = buildStubSources("app", source)

        then: "the generated type names the methods of each executor"
        stubs["app.Reports"].contains('.executedOn("io", "slow", "count")')
        !stubs["app.Reports"].contains('"quick")')

        and: "a method is marked by its own annotation, and otherwise by that of the class of the bean"
        stubs["app.ColdArchive"].contains('.executedOn("scheduled", "restore", "read")')
        stubs["app.ColdArchive"].contains('.executedOn("io", "write")')
        stubs["app.Archive"].contains('.executedOn("blocking", "read")')
        stubs["app.Archive"].contains('.executedOn("io", "write")')

        cleanup:
        workers.close()
    }

    void "a thread that leaves a worker context is again in what it was in"() {
        given: "two applications"
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import type { Supplier } from "java:java.util.function";
import { Runnable } from "java:java.lang";

@Singleton
export class Job implements Runnable {
    async run(): Promise<void> {
        await new Promise((resolve) => setTimeout(resolve, 20));
    }
}

@Singleton
export class Reports {
    @ExecuteOn(TaskExecutors.IO)
    slow(work: Supplier<string>): string {
        return `(${work.get()})`;
    }

    quick(): string {
        return "quick";
    }
}
'''
        Map<String, Object> properties = ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1, "micronaut.typescript.workers": 1]
        ApplicationContext one = buildContext(source, properties, true)
        ApplicationContext other = buildContext(source, properties, true)
        def reports = getBean(one, "app.Reports")
        def others = getBean(other, "app.Reports")
        JsEventLoop loop = eventLoops(one).first()

        when: "an event loop of one calls a method of the other that runs in a worker"
        List<Object> called = loop.submit { [others.slow { "called" }, JsEventLoop.current().is(loop), reports.quick()] }.get(20, TimeUnit.SECONDS)

        then:
        called == ["(called)", true, "quick"]

        when: "that method calls the application of the event loop, whose thread it runs on"
        Runnable job = getBean(one, "app.Job") as Runnable
        List<Object> back = loop.submit {
            [others.slow { reports.quick() }, others.slow { job.run(); "started" }, JsEventLoop.current().is(loop)]
        }.get(20, TimeUnit.SECONDS)

        then: "it runs there, and what is async is not waited for"
        back == ["(quick)", "(started)", true]

        when: "a worker of one calls the other, which calls the first again"
        ExecutorService io = one.getBean(ExecutorService, Qualifiers.byName("io"))
        List<Object> nested = io.submit({
            [reports.slow { others.slow { reports.slow { "nested" } } + reports.slow { "again" } }, JsEventLoop.current()]
        } as Callable).get(20, TimeUnit.SECONDS)

        then:
        nested == ["(((nested))(again))", null]

        and: "another thread finds the worker free"
        io.submit({ reports.slow { "free" } } as Callable).get(20, TimeUnit.SECONDS) == "(free)"

        when: "an event loop of one closes the other"
        List<Object> closed = loop.submit {
            other.close()
            [JsEventLoop.current().is(loop), reports.quick(), reports.slow { "own" }]
        }.get(20, TimeUnit.SECONDS)

        then:
        closed == [true, "quick", "(own)"]

        cleanup:
        other.close()
        one.close()
    }

    void "a method is marked to run on an executor by the method it overrides, and by an annotation that carries the mark"() {
        when:
        Map<String, String> stubs = buildStubSources("app", '''
import { Singleton } from "java:jakarta.inject";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { annotation } from "micronaut";

export const OnBlocking = annotation(ExecuteOn(TaskExecutors.BLOCKING));

@Singleton
export class Base {
    @ExecuteOn(TaskExecutors.IO)
    work(): string {
        return "base";
    }
}

@Singleton
export class Derived extends Base {
    work(): string {
        return "derived";
    }
}

@Singleton
export class Stereotyped {
    @OnBlocking
    slow(): string {
        return "slow";
    }
}
''')

        then: "as Java inherits the annotations of a method, and reads the stereotypes of an annotation"
        stubs["app.Derived"].contains('.executedOn("io", "work")')
        stubs["app.Stereotyped"].contains('.executedOn("blocking", "slow")')
    }

    void "a blocking method of a Java bean is awaited and runs off the event loop"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import type { RateStore } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Singleton
export class Prices {
    constructor(private readonly store: RateStore) {
    }

    async price(sku: string, count: int): Promise<number> {
        const rate = await this.store.findRate(sku);
        await this.store.record(sku, count);
        return rate * count;
    }

    storeName(): string {
        return this.store.name();
    }
}
'''
        ApplicationContext blocking = buildContext(source)
        RateStore store = new RateStore()
        blocking.registerSingleton(RateStore, store)
        def prices = getBean(blocking, "app.Prices")

        expect: "the declared promise is real: both calls ran on a virtual thread, and the method came back to the loop"
        prices.price("abcd", 3).toCompletableFuture().get(5, TimeUnit.SECONDS) == 18.0d
        store.threads() == ["virtual", "virtual"]
        store.recorded() == ["abcd x3"]

        and: "a method that does not block is called as it is"
        prices.storeName() == "rates"

        when:
        def stub = buildStubSources("app", source)["app.Prices"]

        then: "the build wrote the calls, numbered"
        stub.contains('JsBlockingMethods.of(store, this).method("findRate", 0, java.lang.String.class).method("record", 1, java.lang.String.class, int.class).build()')
        stub.contains('return ((RateStore) target).findRate((String) arguments.get(0));')

        cleanup:
        blocking.close()
    }

    void "a blocking method the framework implements for a class is awaited and runs off the event loop"() {
        given:
        String source = '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { BlockingWork, Kept } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { Ledger } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Introspected
export class Note {
    constructor(public text: string) {
    }
}

export interface Notes extends Ledger<Note> {
}

@Kept
export abstract class Notes {
    abstract here(): string;
}

@Singleton
export class Desk {
    constructor(private readonly notes: Notes) {
    }

    async kept(): Promise<string> {
        const answer = this.notes.keep(new Note("first"));
        const note = await answer;
        return `${answer instanceof Promise} ${note instanceof Note} ${note.text}`;
    }

    async threads(): Promise<string[]> {
        return [await this.notes.thread(), this.notes.here() === BlockingWork.thread() ? "the loop" : "elsewhere"];
    }

    async refused(): Promise<string> {
        // a call that fails rejects its promise, and throws nothing where it is made
        const answer = this.notes.refuse("not today");
        try {
            await answer;
            return "kept";
        } catch (e) {
            return `${answer instanceof Promise} ${(e as Error).message}`;
        }
    }
}
'''
        ApplicationContext context = buildContext(source)
        context.registerSingleton(LedgerInterceptor, new LedgerInterceptor())
        def desk = getBean(context, "app.Desk")

        expect: "a method of the Java interface that blocks returns the promise it is declared to return, with the data it was given"
        desk.kept().toCompletableFuture().get(5, TimeUnit.SECONDS) == "true true first"

        and: "it ran on a thread that may block, where a method the class declares itself runs on the loop"
        desk.threads().toCompletableFuture().get(5, TimeUnit.SECONDS) == ["virtual", "the loop"]

        and: "what it throws rejects the promise"
        desk.refused().toCompletableFuture().get(5, TimeUnit.SECONDS) == "true not today"

        when:
        def stub = buildStubSources("app", source)["app.Notes"]

        then: "the build wrote the calls, numbered, of the object of the class itself"
        stub.contains('.providedBlocking(JsBlockingMethods.of(this, this)')
        stub.contains('.method("keep", 0, app.Note.class)')
        stub.contains('return ((Notes) target).keep((Note) arguments.get(0));')

        cleanup:
        context?.close()
    }

    void "an interface extends Java interfaces with overloads of one name by way of an alias of their intersection"() {
        given: "two interfaces that both have a count, one of which blocks, and advice that implements them"
        java('''
package queries;

import io.micronaut.core.annotation.Blocking;

@Blocking
public interface Crud<E, K> {
    long count();

    E save(E entity);

    String remove(Iterable<E> entities);
}
''', '''
package queries;

public interface Specifications<E> {
    long count(String specification);

    String describe(E example);

    String save(One<E> function);

    String save(Two<E> function);

    String remove(Matching<E> matching);

    interface Matching<E> {
        boolean matches(E entity);

        default Matching<E> or(Matching<E> other) {
            return entity -> matches(entity) || other.matches(entity);
        }

        static <E> Matching<E> where(Matching<E> matching) {
            return matching;
        }
    }

    interface One<E> {
        String apply(E entity);
    }

    interface Two<E> {
        String apply(E entity, String more);
    }
}
''', '''
package queries;

import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;

public class Queries implements MethodInterceptor<Object, Object> {
    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        Object[] arguments = context.getParameterValues();
        return switch (context.getMethodName()) {
            case "count" -> arguments.length == 0 ? 10L : (long) ((String) arguments[0]).length();
            case "remove" -> arguments[0] instanceof Specifications.Matching<?> ? "matching"
                : ((Iterable<?>) arguments[0]).iterator().next().getClass().getSimpleName();
            case "save" -> arguments[0] instanceof Specifications.One<?> ? "one" : arguments[0] instanceof Specifications.Two<?> ? "two" : arguments[0];
            default -> arguments[0].getClass().getSimpleName();
        };
    }
}
''', '''
package queries;

import io.micronaut.aop.Introduction;
import io.micronaut.context.annotation.Type;
import jakarta.inject.Singleton;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Introduction
@Type(Queries.class)
@Singleton
@Retention(RetentionPolicy.RUNTIME)
public @interface Repository {
}
''')
        String source = '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Crud, Repository, Specifications } from "java:queries";
import type { long } from "micronaut";

@Introspected
export class Person {
    constructor(public name: string) {
    }
}

type Queried<E> = Specifications<E> & Crud<E, long>;

export interface People extends Queried<Person> {
}

@Repository
export abstract class People {
}

@Singleton
export class Desk {
    constructor(private readonly people: People) {
    }

    async counts(): Promise<string> {
        const all: number = await this.people.count();
        const some: number = this.people.count("four");
        return `${all} ${some}`;
    }

    async saved(): Promise<string> {
        const person = await this.people.save(new Person("Ada"));
        return `${person.name} ${this.people.describe(person)}`;
    }

    // to the overload whose interface takes as many parameters, and to none that blocks
    functions(): string {
        const two: string = this.people.save((entity: Person, more: string) => entity.name + more);
        const one: string = this.people.save(entity => entity.name);
        return `${one} ${two}`;
    }

    // one that Java hands back is of the interface it was given as, and of no other the engine makes of it
    async removed(): Promise<string> {
        const ada = Specifications.Matching.where<Person>(entity => entity.name === "Ada");
        const matching: string = this.people.remove(ada);
        const either: string = this.people.remove(ada.or(entity => false));
        const listed = this.people.remove([new Person("Ada")]);
        return `${matching} ${either} ${listed instanceof Promise} ${await listed}`;
    }
}
'''

        when:
        ApplicationContext context = buildContext(source)
        Class<?> queries = context.classLoader.loadClass("queries.Queries")
        context.registerSingleton(queries, queries.getDeclaredConstructor().newInstance())
        def desk = getBean(context, "app.Desk")

        then: "each call goes to the overload of its interface, and only the one that blocks is awaited"
        desk.counts().toCompletableFuture().get(5, TimeUnit.SECONDS) == "10 4"
        desk.saved().toCompletableFuture().get(5, TimeUnit.SECONDS) == "Ada Person"
        desk.functions() == "one two"
        desk.removed().toCompletableFuture().get(5, TimeUnit.SECONDS) == "matching matching true Person"

        and: "to Java the class implements both, with their type arguments"
        def people = context.classLoader.loadClass("app.People")
        people.genericInterfaces*.typeName.containsAll(["queries.Crud<app.Person, java.lang.Long>", "queries.Specifications<app.Person>"])

        cleanup:
        context?.close()
    }

    void "an error thrown on the loop of a bean with one object is caught on another loop as an error of its class"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { OneObject } from "java:io.micronaut.context.typescript";

export class Refused extends Error {
    constructor(readonly code: number) {
        super(`refused ${code}`);
    }
}

@Singleton
@OneObject
export class Gate {
    async open(code: number): Promise<string> {
        await Promise.resolve();
        throw new Refused(code);
    }

    shut(code: number): string {
        throw new Refused(code);
    }
}

@Singleton
export class Visitor {
    constructor(private readonly gate: Gate) {
    }

    async visit(): Promise<string> {
        try {
            return await this.gate.open(7);
        } catch (e) {
            return e instanceof Refused ? `${e.code} ${e.message}` : `not the class: ${e}`;
        }
    }

    knock(): string {
        try {
            return this.gate.shut(8);
        } catch (e) {
            return e instanceof Refused ? `${e.code} ${e.message}` : `not the class: ${e}`;
        }
    }
}
''')
        def visitor = getBean(context, "app.Visitor")
        def loops = eventLoops(context).loops()

        expect: "each loop catches the error of the class, the one of the gate's loop and the other alike, awaited or not"
        loops.collect { loop -> loop.submit { visitor.visit() }.get(5, TimeUnit.SECONDS).toCompletableFuture().get(5, TimeUnit.SECONDS) } == ["7 refused 7", "7 refused 7"]
        loops.collect { loop -> loop.submit { visitor.knock() }.get(5, TimeUnit.SECONDS) } == ["8 refused 8", "8 refused 8"]

        cleanup:
        context?.close()
    }

    void "a method marked to run on every loop does so when TypeScript calls it too"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { EveryLoop, LoopLocal } from "java:io.micronaut.context.typescript";

@Singleton
export class Settings {
    @LoopLocal
    private mode = "off";

    @EveryLoop
    configure(mode: string): void {
        this.mode = mode;
    }

    current(): string {
        return this.mode;
    }
}

@Singleton
export class Admin {
    constructor(private readonly settings: Settings) {
    }

    switchOn(): void {
        this.settings.configure("on");
    }

    plain(): string {
        const own = new Settings();
        own.configure("alone");
        return own.current();
    }
}
''')
        def admin = getBean(context, "app.Admin")
        def settings = getBean(context, "app.Settings")
        def loops = eventLoops(context).loops()

        when: "TypeScript on the first loop calls the method"
        loops[0].submit { admin.switchOn() }.get(5, TimeUnit.SECONDS)

        then: "the object of every loop has run it"
        new PollingConditions(timeout: 5).eventually {
            assert loops.collect { loop -> loop.submit { settings.current() }.get(5, TimeUnit.SECONDS) } == ["on", "on"]
        }

        and: "an object that is no bean runs the method itself"
        loops[1].submit { admin.plain() }.get(5, TimeUnit.SECONDS) == "alone"

        cleanup:
        context?.close()
    }
}
