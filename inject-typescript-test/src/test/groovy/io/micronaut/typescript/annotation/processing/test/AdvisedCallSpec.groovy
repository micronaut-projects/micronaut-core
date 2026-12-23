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
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.annotation.Value
import io.micronaut.core.annotation.Blocking
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.writer.BeanDefinitionWriter
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder


import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Advice written in TypeScript around the methods of TypeScript classes: which interceptor runs, what it changes, and what
 * a call from Java, from another class and from the class itself is answered.
 */
class AdvisedCallSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { EachBean, EachProperty, Executable, Parameter, Prototype, Value } from "java:io.micronaut.context.annotation";
import { Blocking } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { OneObject } from "java:io.micronaut.context.typescript";
import { IllegalStateException } from "java:java.lang";
import { CompletableFuture, TimeUnit } from "java:java.util.concurrent";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";
import type { JavaFuture, int } from "micronaut";

export const Logged = annotation(Around);
'''

    private static final String RECORDING = IMPORTS + '''
@Singleton
@InterceptorBean(Logged)
export class Recording implements MethodInterceptor.Required<any, any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(context.getMethodName());
        return context.proceed();
    }
}
'''

    private final Recorder recorder = new Recorder()

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.singletons(recorder)
    }

    // the names that were recorded since the last time this was asked for
    private List<String> recorded() {
        List<String> all = recorder.recorded().collect { it.substring(0, it.indexOf(" on ")) }
        List<String> added = all.drop(seen)
        seen = all.size()
        return added
    }

    private int seen = 0

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS)
    }

    void "an interceptor reads, changes and refuses the arguments, and changes the result"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
@InterceptorBean(Logged)
export class Changing implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        for (const parameter of context.getParameters().values()) {
            const value = parameter.getValue();
            if (value == null) {
                throw new Error(`Null parameter [${parameter.getName()}] is not allowed`);
            }
            if (typeof value === "string") {
                parameter.setValue(`changed ${value}`);
            } else if (typeof value === "number") {
                parameter.setValue(value * 2);
            }
        }
        return `${context.proceed()} processed`;
    }
}

@Logged
@OneObject
export class Work {
    private label = "";

    constructor(@Value("${foo.bar}") private readonly value: string) {
    }

    get name(): string {
        return this.label;
    }

    set name(name: string) {
        this.label = name;
    }

    both(name: string, value: int): string {
        return `${this.value} ${name} ${value}`;
    }

    none(): string {
        return "no args";
    }
}

@Singleton
export class Partly {
    constructor(@Value("${foo.bar}") private readonly value: string) {
    }

    @Logged
    one(name: string): string {
        return `${this.value} ${name}`;
    }
}

@Singleton
export class Caller {
    constructor(private readonly partly: Partly) {
    }

    call(name: string): string {
        return this.partly.one(name);
    }
}
''', ["foo.bar": "test"])
        def work = getBean(context, "app.Work")
        def partly = getBean(context, "app.Partly")
        def constructor = { String name -> getBeanDefinition(context, "app." + name).constructor.arguments[0].annotationMetadata }

        expect:
        work.both("original", 5) == "test changed original 10 processed"
        work.none() == "no args processed"
        partly.one("foo") == "test changed foo processed"
        getBean(context, "app.Caller").call("foo") == "test changed foo processed"
        constructor("Work").hasAnnotation(Value)
        constructor("Partly").hasAnnotation(Value)

        when: "a setter is a method, which the advice of the class applies to"
        work.setName("set")

        then:
        work.getName() == "changed set processed"

        when:
        partly.one(null)

        then:
        RuntimeException refused = thrown()
        refused.message.contains("Null parameter [name] is not allowed")

        when:
        getBean(context, "app.Caller").call(null)

        then:
        refused = thrown()
        refused.message.contains("Null parameter [name] is not allowed")

        cleanup:
        context.close()
    }

    void "the interceptors of the annotations of a method run, and one of several annotations where the method has all"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export const First = annotation(Around);
export const Second = annotation(Around);
export const FirstAlias = annotation(First);

export abstract class Named implements MethodInterceptor.Required<any, any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(this.constructor.name);
        return context.proceed();
    }
}

@Singleton
@InterceptorBean(First)
export class FirstInterceptor extends Named {
}

@Singleton
@InterceptorBean(Second)
export class SecondInterceptor extends Named {
}

@Singleton
@InterceptorBean([First, Second])
export class BothInterceptor extends Named {
}

@Singleton
export class Test {
    @First
    first(): string {
        return "first";
    }

    @Second
    second(): string {
        return "second";
    }

    @First
    @Second
    both(): string {
        return "both";
    }

    @FirstAlias
    alias(): string {
        return "alias";
    }
}
''')
        def test = getBean(context, "app.Test")

        expect:
        test.first() == "first"
        recorded() == ["FirstInterceptor"]
        test.second() == "second"
        recorded() == ["SecondInterceptor"]
        test.both() == "both"
        recorded().toSet() == ["FirstInterceptor", "SecondInterceptor", "BothInterceptor"] as Set
        test.alias() == "alias"
        recorded() == ["FirstInterceptor"]

        cleanup:
        context.close()
    }

    void "a class that is advised has the methods it inherits, and an abstract class that is advised is no bean"() {
        given:
        java('''
package contracts;

public interface Contract {
    String send(String value, String source);

    default String send(String value) {
        return send(value, "default");
    }
}
''')
        ApplicationContext context = buildContext(RECORDING + '''
import type { Contract } from "java:contracts";

export abstract class Service {
    abstract contract(): string;
}

export abstract class Base extends Service {
    @Logged
    base(): string {
        return "base";
    }
}

@Logged
export abstract class AnnotatedBase {
    abstract missing(): string;
}

@Singleton
export class Impl extends Base {
    @Logged
    own(): string {
        return "own";
    }

    contract(): string {
        return "contract";
    }
}

export class Overridden {
    @Blocking
    @Executable
    some(): string {
        return "overridden";
    }
}

@Logged
@Singleton
export class Overriding extends Overridden {
    override some(): string {
        return "overriding";
    }
}

@Logged
@Singleton
export class Defaults implements Contract.Required {
    send(value: string, source: string): string {
        return `${value}:${source}`;
    }
}
''')
        def impl = getBean(context, "app.Impl")
        def some = getBeanDefinition(context, "app.Overriding").getRequiredMethod("some")
        def isDefined = { String name ->
            try {
                context.classLoader.loadClass('app.$' + name + BeanDefinitionWriter.CLASS_SUFFIX)
                return true
            } catch (ClassNotFoundException e) {
                return false
            }
        }

        expect:
        [impl.own(), impl.base(), impl.contract()] == ["own", "base", "contract"]
        recorded() == ["own", "base"]
        context.getBean(context.classLoader.loadClass("app.Service")).is(impl)
        !isDefined("Service")
        !isDefined("Base")

        and: "the annotations of the method that is overridden"
        some.hasAnnotation(Blocking)
        !some.hasDeclaredAnnotation(Blocking)
        getBean(context, "app.Overriding").some() == "overriding"
        recorded() == ["some"]

        and: "a default method of Java"
        getBean(context, "app.Defaults").send("value") == "value:default"
        recorded().contains("send")

        cleanup:
        context.close()
    }

    void "a call that a class makes to itself is advised, and runs on the object that made it"() {
        given:
        ApplicationContext context = buildContext(RECORDING + '''
@Singleton
export class Greeting {
    private last: Greeting | null = null;

    hello(name: string): string {
        return `${this.greet("Hello " + name, ".")} ${this.last === this}`;
    }

    @Logged
    greet(greeting: string, suffix: string): string {
        this.last = this;
        return greeting + suffix;
    }

    plain(value: string): string {
        return this.helper(value);
    }

    helper(value: string): string {
        return value + "!";
    }

    async later(name: string): Promise<string> {
        return `${await this.greetLater("Hello " + name)} ${this.last === this}`;
    }

    @Logged
    async greetLater(greeting: string): Promise<string> {
        this.last = this;
        await null;
        return greeting;
    }
}

@Prototype
export class Counting {
    private count = 0;

    hello(): string {
        this.count = 1;
        return this.greet();
    }

    @Logged
    greet(): string {
        return `${this.count}`;
    }
}

@Singleton
export class Caller {
    constructor(private readonly greeting: Greeting) {
    }

    call(name: string): string {
        return this.greeting.hello(name);
    }

    async later(name: string): Promise<string> {
        return await this.greeting.later(name);
    }
}
''')
        def greeting = getBean(context, "app.Greeting")
        def caller = getBean(context, "app.Caller")
        def counting = getBean(context, "app.Counting")

        expect:
        greeting.hello("Fred") == "Hello Fred. true"
        recorded() == ["greet"]
        caller.call("Bob") == "Hello Bob. true"
        recorded() == ["greet"]
        greeting.plain("x") == "x!"
        recorded() == []

        and: "a method that returns a promise"
        await(greeting.later("Fred")) == "Hello Fred true"
        recorded() == ["greetLater"]
        await(caller.later("Bob")) == "Hello Bob true"
        recorded() == ["greetLater"]
        await(greeting.greetLater("Hi")) == "Hi"
        recorded() == ["greetLater"]

        and: "a prototype"
        counting.hello() == "1"
        counting.hello() == "1"
        recorded() == ["greet", "greet"]

        cleanup:
        context.close()
    }

    void "a call of an advised method leaves out arguments the method has defaults for"() {
        given:
        ApplicationContext context = buildContext(RECORDING + '''
@Singleton
export class Greeting {
    hello(name: string): string {
        return this.greet(name) + this.greet(name, "?") + this.greet(name, "!", 2);
    }

    @Logged
    greet(greeting: string, suffix: string = ".", times: int = 1): string {
        return (greeting + suffix).repeat(times);
    }
}
''')

        expect:
        getBean(context, "app.Greeting").hello("a") == "a.a?a!a!"
        recorded() == ["greet", "greet", "greet"]

        cleanup:
        context.close()
    }

    void "a call of an advised method passes any number of values to a rest parameter"() {
        given:
        ApplicationContext context = buildContext(RECORDING + '''
@Singleton
export class Formatter {
    all(): string {
        return this.fmt("a", "b", "c");
    }

    @Logged
    fmt(...values: string[]): string {
        return values.join("|");
    }
}
''')

        expect:
        getBean(context, "app.Formatter").all() == "a|b|c"
        recorded() == ["fmt"]

        cleanup:
        context.close()
    }

    void "an error that passes through advice is the error it was"() {
        given:
        ApplicationContext context = buildContext(RECORDING + '''
export class EmailAlreadyUsed extends Error {
    constructor(readonly email: string) {
        super("duplicate email");
    }
}

@Singleton
export class Users {
    static last: EmailAlreadyUsed | null = null;

    @Logged
    create(): string {
        Users.last = new EmailAlreadyUsed("a@b.c");
        throw Users.last;
    }

    @Logged
    plain(): string {
        throw new RangeError("out of range");
    }

    @Logged
    java(): string {
        throw new IllegalStateException("java");
    }

    selfCall(): string {
        try {
            return this.create();
        } catch (e) {
            return e instanceof EmailAlreadyUsed ? `${e.message} ${e === Users.last}` : "other";
        }
    }

    @Logged
    async createLater(): Promise<string> {
        await null;
        Users.last = new EmailAlreadyUsed("later@b.c");
        throw Users.last;
    }

    @Logged
    async javaLater(): Promise<string> {
        await null;
        throw new IllegalStateException("java later");
    }
}

@Singleton
export class Signup {
    constructor(private readonly users: Users) {
    }

    create(): string {
        try {
            return this.users.create();
        } catch (e) {
            return e instanceof EmailAlreadyUsed ? `${e.email} ${e === Users.last}` : `other ${e}`;
        }
    }

    failures(): string {
        const caught: string[] = [];
        try {
            this.users.plain();
        } catch (e) {
            caught.push(e instanceof RangeError ? e.message : `other ${e}`);
        }
        try {
            this.users.java();
        } catch (e) {
            caught.push(e instanceof IllegalStateException ? e.getMessage()! : `other ${e}`);
        }
        return caught.join(" ");
    }

    async later(): Promise<string> {
        const caught: string[] = [];
        try {
            await this.users.createLater();
        } catch (e) {
            caught.push(e instanceof EmailAlreadyUsed ? `${e.email} ${e === Users.last}` : `other ${e}`);
        }
        try {
            await this.users.javaLater();
        } catch (e) {
            caught.push(e instanceof IllegalStateException ? e.getMessage()! : `other ${e}`);
        }
        return caught.join(" ");
    }
}
''')
        def signup = getBean(context, "app.Signup")

        expect:
        signup.create() == "a@b.c true"
        signup.failures() == "out of range java"
        getBean(context, "app.Users").selfCall() == "duplicate email true"
        await(signup.later()) == "later@b.c true java later"

        when: "Java catches the exception of the class"
        getBean(context, "app.Users").create()

        then:
        RuntimeException failure = thrown()
        failure.class.name == "app.EmailAlreadyUsed"
        failure.message == "duplicate email"

        cleanup:
        context.close()
    }

    void "an interceptor that completes the stage later, on another thread, holds up nobody"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
import type { Executor } from "java:java.util.concurrent";
import { Function as JavaFunction } from "java:java.util.function";

@Singleton
@InterceptorBean(Logged)
export class Delaying implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        const stage = context.proceed() as any;
        return stage.toCompletableFuture().thenApplyAsync(JavaFunction.identity(), CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS));
    }
}

export class Rejected extends Error {
    constructor(readonly response: string) {
        super("rejected");
    }
}

@Singleton
export class Schedule {
    @Logged
    async greet(greeting: string): Promise<string> {
        return greeting;
    }

    @Logged
    async reject(key: string): Promise<string> {
        throw new Rejected(`response for ${key}`);
    }

    async hello(name: string): Promise<string> {
        return await this.greet(`Hello ${name}`);
    }
}

@Singleton
export class Caller {
    constructor(private readonly schedule: Schedule) {
    }

    async call(name: string): Promise<string> {
        return await this.schedule.hello(name);
    }

    async reject(key: string): Promise<string> {
        try {
            return await this.schedule.reject(key);
        } catch (e) {
            return e instanceof Rejected ? e.response : `other ${e}`;
        }
    }
}
''')
        def schedule = getBean(context, "app.Schedule")
        def caller = getBean(context, "app.Caller")
        def submitted = { Closure<CompletionStage<String>> call -> await(CompletableFuture.supplyAsync { call() }.get(5, TimeUnit.SECONDS)) }

        expect:
        submitted { schedule.greet("Hi") } == "Hi"
        submitted { schedule.hello("Fred") } == "Hello Fred"
        submitted { caller.call("Bob") } == "Hello Bob"
        submitted { caller.reject("devoxx") } == "response for devoxx"

        cleanup:
        context.close()
    }

    void "a bean for each name is advised by proceeding to the target of its name, #description"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + """
@EachProperty($eachProperty)
export class ChannelConfiguration {
    sender = "";

    constructor(@Parameter readonly name: string) {
    }
}

@EachBean(ChannelConfiguration)
@Logged
export class Channel {
    constructor(private readonly configuration: ChannelConfiguration) {
    }

    send(message: string): string {
        return `\${message} from \${this.configuration.sender}`;
    }
}

@Prototype
@InterceptorBean(Logged)
export class LabelInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return `[x] \${context.proceed()}`;
    }
}
""", ["labelled-channels.sms.sender": "Fred", "labelled-channels.email.sender": "Bob"])
        def channel = { String name -> getBean(context, "app.Channel", Qualifiers.byName(name)) }

        expect:
        channel("sms").send("Hello") == "[x] Hello from Fred"
        channel("email").send("Hello") == "[x] Hello from Bob"
        channel("sms").send("Hi") == "[x] Hi from Fred"

        cleanup:
        context.close()

        where:
        description         | eachProperty
        "without a primary" | '"labelled-channels"'
        "with a primary"    | '{ value: "labelled-channels", primary: "sms" }'
    }

    void "concurrent calls of an advised prototype all reach a target"() {
        given:
        ApplicationContext context = buildContext(RECORDING.replace('this.recorder.record(context.getMethodName());', '') + '''
import { Inject } from "java:jakarta.inject";

@Singleton
export class Repository {
    name(): string {
        return "repository";
    }
}

@Prototype
export class Helper {
    @Inject
    readonly repository!: Repository;
}

@Prototype
export class Service {
    @Inject
    private readonly repository!: Repository;

    @Inject
    private readonly helper!: Helper;

    @Logged
    find(): string {
        return this.helper ? this.repository.name() : "none";
    }
}
''')
        def service = getBean(context, "app.Service")
        def executor = Executors.newFixedThreadPool(8)

        when:
        def found = (1..8).collect { executor.submit({ (1..100).collect { service.find() }.toSet() } as java.util.concurrent.Callable) }*.get(120, TimeUnit.SECONDS)

        then:
        found.toSet() == [["repository"] as Set] as Set

        cleanup:
        executor?.shutdownNow()
        context.close()
    }

    void "an async generator that is advised gives every item, and is closed when its reader leaves it"() {
        given:
        ApplicationContext context = buildContext(RECORDING + '''
import { NotBlank } from "java:jakarta.validation.constraints";

@Singleton
export class Streaming {
    private events: string[] = [];

    async *plain(prefix: string): AsyncGenerator<string> {
        for (let i = 0; i < 3; i++) {
            yield prefix + i;
        }
    }

    @Logged
    async *advised(prefix: string): AsyncGenerator<string> {
        yield* this.plain(prefix);
    }

    async *validated(@NotBlank prefix: string): AsyncGenerator<string> {
        yield* this.plain(prefix);
    }

    @Logged
    async *paused(prefix: string): AsyncGenerator<string> {
        try {
            this.events.push("yield0");
            yield prefix + 0;
            await new Promise(resolve => setTimeout(resolve, 60_000));
            this.events.push("yield1");
            yield prefix + 1;
        } finally {
            this.events.push("closed");
        }
    }

    async collect(method: "plain" | "advised" | "validated", prefix: string): Promise<string> {
        const items: string[] = [];
        for await (const item of this[method](prefix)) {
            items.push(item);
        }
        return items.join("|");
    }

    async first(): Promise<string> {
        for await (const item of this.paused("first-")) {
            return item;
        }
        return "none";
    }

    log(): string {
        return this.events.join(",");
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        def streaming = getBean(context, "app.Streaming")

        expect: "read in TypeScript and from Java, each call on its own"
        ["plain": [], "advised": ["advised", "advised", "advised"], "validated": []].each { method, calls ->
            assert await(streaming.collect(method, "a-")) == "a-0|a-1|a-2"
            assert await(streaming.collect(method, "b-")) == "b-0|b-1|b-2"
            assert reactor.core.publisher.Flux.from(streaming."$method"("c-")).collectList().block() == ["c-0", "c-1", "c-2"]
            assert recorded() == calls
        }

        and: "left after the first item"
        await(streaming.first()) == "first-0"
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert streaming.log() == "yield0,closed"
        }

        when:
        await(streaming.collect("validated", ""))

        then:
        java.util.concurrent.ExecutionException invalid = thrown()
        invalid.cause.message.contains("validated.prefix: must not be blank")

        cleanup:
        context.close()
    }

    void "a method that Java runs for a class gives it the array, the map or the set that the class declares"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
import { Introduction } from "java:io.micronaut.aop";
import { ArrayList, List, Map as JavaMaps, Set as JavaSets } from "java:java.util";
import type { JavaList } from "micronaut";

export const Listed = annotation(Introduction);

@Singleton
@InterceptorBean(Listed)
export class Lister implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        const names = new ArrayList<string>(List.of("b", "a"));
        switch (context.getMethodName()) {
            case "later":
                return CompletableFuture.completedFuture(names);
            case "counts":
            case "record":
                return JavaMaps.of("a", 1);
            case "unique":
                return JavaSets.of("a");
            default:
                return names;
        }
    }
}

@Listed
@Singleton
export abstract class Names {
    abstract now(): string[];
    abstract later(): Promise<string[]>;
    abstract counts(): Map<string, number>;
    abstract record(): Record<string, number>;
    abstract unique(): Set<string>;
    abstract java(): JavaList<string>;

    async all(): Promise<string> {
        const seen: string[] = [];
        this.now().forEach((name, index) => seen.push(name + index));
        const later = await this.later();
        return [seen.join(), this.now().sort().join(), later.sort().join(), this.counts().get("a"), this.unique().has("a"),
            this.java().size(), Array.isArray(this.now()), this.record().a, Object.keys(this.record()).join()].join(" ");
    }
}

@Singleton
@InterceptorBean(Logged)
export class Copying implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

@Logged
@Singleton
export class Advised {
    names(): string[] {
        return ["b", "a"];
    }

    async later(): Promise<readonly string[]> {
        return ["d", "c"];
    }
}

@Singleton
export class Caller {
    constructor(private readonly advised: Advised) {
    }

    async called(): Promise<string> {
        const later = await this.advised.later();
        return this.advised.names().sort().join() + " " + [...later].sort().join();
    }

    sorted(names: string[]): string {
        return names.sort().map((name, index) => name + index).join();
    }

    keys(counts: Record<string, number>): string {
        return Object.keys(counts).join();
    }

    first(names: JavaList<string>): string {
        return names.get(0);
    }
}
''')

        when:
        def names = getBean(context, "app.Names")
        def caller = getBean(context, "app.Caller")
        List<String> given = new ArrayList<>(["b", "a"])

        then: "what the framework implements"
        await(names.all()) == "b0,a1 a,b a,b 1 true 2 true 1 a"

        and: "what advice runs around"
        await(caller.called()) == "a,b c,d"

        and: "what a method is given, which leaves the list of the caller as it is"
        caller.sorted(given) == "a0,b1"
        given == ["b", "a"]
        caller.first(given) == "b"
        caller.keys([one: 1d, two: 2d]) == "one,two"

        cleanup:
        context.close()
    }
}
