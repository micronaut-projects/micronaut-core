package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.typescript.annotation.processing.test.fixture.RateStore
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup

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
        eventLoops().loops().get(0).submit { greeter.reset() }.get(5, TimeUnit.SECONDS)

        then: "the other is not"
        eventLoops().loops().collect { loop -> loop.submit { greeter.next() }.get(5, TimeUnit.SECONDS) } == [1, 3]
    }

    void "a TypeScript bean is created with the TypeScript and Java beans its constructor takes"() {
        given:
        def greeter = getBean(context, "app.Greeter")
        def welcome = getBean(context, "app.Welcome")
        def loop = eventLoops().loops().get(1)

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
        stubs["app.Greeter"].contains('JsRuntime.bean("/app/source.js", "Greeter", new Object[]{})')
        stubs["app.Greeter"].contains('this.micronautJsBean.call("greet", java.lang.String.class, new Object[]{name})')
        stubs["app.Greeter"].contains('this.micronautJsBean.callAsync("later", java.lang.String.class, new Object[]{name})')
        stubs["app.Greeter"].contains('this.micronautJsBean.callPublisher("spell", java.lang.String.class, new Object[]{word})')
        stubs["app.Welcome"].contains('JsRuntime.bean("/app/source.js", "Welcome", new Object[]{greeter,context})')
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
        stub.contains('return this.micronautBlocking0.findRate((String) arguments.get(0));')

        cleanup:
        blocking.close()
    }
}
