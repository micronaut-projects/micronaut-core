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
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.inject.BeanDefinition
import io.micronaut.typescript.annotation.processing.test.fixture.Fetcher
import io.micronaut.typescript.annotation.processing.test.fixture.Group
import io.micronaut.typescript.annotation.processing.test.fixture.Judge
import io.micronaut.typescript.annotation.processing.test.fixture.Marked
import io.micronaut.typescript.annotation.processing.test.fixture.StubInterceptor
import io.micronaut.typescript.annotation.processing.test.fixture.Tagged
import io.micronaut.typescript.compiler.TypeScriptCompilationException

/**
 * What a TypeScript class has from the Java interfaces it implements: the annotations of the methods it writes, the
 * default methods, and the abstract methods the framework implements for an abstract class.
 */
class JavaSupertypeSpec extends AbstractTypeScriptTypeElementSpec {

    void "a class has the routes of the Java interface it implements, also the one a default method serves"() {
        given:
        String source = '''\
import { Controller } from "java:io.micronaut.http.annotation";
import { GreetingApi } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Controller
export class GreetingController implements GreetingApi.Required {
    greet(name: string): string {
        return `Hello ${name}`;
    }
}
'''
        BeanDefinition definition = buildBeanDefinition("app", "GreetingController", source)

        expect:
        definition.executableMethods*.name.sort() == ["greet", "shout"]
        definition.findMethod("greet", String).get().stringValue(Get).get() == "/api/greet/{name}"
        definition.findMethod("shout", String).get().stringValue(Get).get() == "/api/shout/{name}"

        and: "what is put on the class reaches the method it inherits"
        definition.findMethod("shout", String).get().hasStereotype(Controller)

        when:
        ApplicationContext context = buildContext(source)

        then:
        getBean(context, "app.GreetingController").shout("Sam") == "HELLO SAM"

        cleanup:
        context?.close()
    }

    void "a method that implements a Java method has the signature of the Java method"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { Measured } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Shelf implements Measured.Required<string> {
    private readonly keys: string[] = [];

    size(): number {
        return 3;
    }

    total(start: number): number {
        return start + this.keys.length;
    }

    boxed(value: number): number {
        return value + 1;
    }

    ratio(part: number, whole: number): number {
        return part / whole;
    }

    first(): string {
        return "books";
    }

    keep<S extends string>(item: S): S {
        return item;
    }

    put(key: string, count?: number): void {
        this.keys.push(count === undefined ? key : `${key} x${count}`);
    }

    kept(): string {
        return this.keys.join(", ");
    }
}
'''
        ApplicationContext context = buildContext(source)
        def shelf = getBean(context, "app.Shelf")
        def loop = eventLoops(context).loops().get(0)
        String stub = buildStubSources("app", source)["app.Shelf"]

        expect: "Java calls every method of the interface, also the two of one name"
        loop.submit { [shelf.describe(), shelf.kept()] }.get(5, java.util.concurrent.TimeUnit.SECONDS) ==
            ["3 of books, total 12, boxed 5, ratio 0.25, kept books", "described, counted x2"]

        and: "the Java type declares what the interface declares"
        stub.contains("public int size()")
        stub.contains("public long total(long start)")
        stub.contains("public Integer boxed(Integer value)")
        stub.contains("public float ratio(short part, byte whole)")
        stub.contains("public String first()")
        stub.contains("public void put(String key)")
        stub.contains("public void put(String key, int count)")

        cleanup:
        context?.close()
    }

    void "a generic Java interface that is implemented without a type argument is implemented with the defaults of its declaration"() {
        given: "TypeScript reads any for the type variable that is not named, and the method is written with it"
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Judge } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { JavaList } from "micronaut";

@Singleton
export class Lenient implements Judge {
    judge(subject: any, others: JavaList<any> | readonly any[]): string {
        return `${subject} is fine among ${[...others].length}`;
    }
}

@Singleton
export class Strict implements Judge<string> {
    judge(subject: string, others: JavaList<string> | readonly string[]): string {
        return `${subject.toUpperCase()} among ${[...others].join(" and ")}`;
    }
}
''', [:])

        expect: "the Java type of each overrides the method of the interface, with a type argument or without"
        (getBean(context, "app.Lenient") as Judge).judge("this", ["that", "those"]) == "this is fine among 2"
        (getBean(context, "app.Strict") as Judge).judge("this", ["that", "those"]) == "THIS among that and those"
        context.getBeansOfType(Judge).size() == 2

        cleanup:
        context?.close()
    }

    void "an async method that implements a Java method which may block is waited for by Java"() {
        given: "the declarations give a method marked @Blocking as one that returns a promise"
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Fetcher } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Slow implements Fetcher {
    async fetch(name: string): Promise<string> {
        await new Promise((resolve) => setTimeout(resolve, 20));
        if (name === "nothing") {
            throw new Error("nothing to fetch");
        }
        return `fetched ${name}`;
    }
}

@Singleton
export class Caller {
    constructor(private readonly slow: Slow) {
    }

    // from JavaScript the method is called as it is written, and awaited
    async viaTypeScript(name: string): Promise<string> {
        return await this.slow.fetch(name);
    }
}
''', [:])
        Fetcher fetcher = getBean(context, "app.Slow") as Fetcher

        expect: "a thread of Java is handed the value, once the promise has settled"
        fetcher.fetch("this") == "fetched this"
        getBean(context, "app.Caller").viaTypeScript("that").toCompletableFuture().get(10, java.util.concurrent.TimeUnit.SECONDS) == "fetched that"

        when: "the promise is rejected"
        fetcher.fetch("nothing")

        then: "the caller is thrown what it was rejected with"
        Exception e = thrown()
        e.message.contains("nothing to fetch")

        when: "an event loop calls the Java method, which it cannot wait for"
        eventLoops(context).next().submit({ fetcher.fetch("on a loop") } as java.util.function.Supplier).get(10, java.util.concurrent.TimeUnit.SECONDS)

        then:
        Exception refused = thrown()
        (refused.cause ?: refused).message.contains("returns a promise, and the Java method it implements returns the value")

        cleanup:
        context?.close()
    }

    void "an async method that implements a Java method which returns nothing is waited for by a thread that can wait"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { Runnable } from "java:java.lang";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { Fetcher } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { Supplier } from "java:java.util.function";
import { CompletableFuture } from "java:java.util.concurrent";
import { IllegalStateException } from "java:java.lang";

@Singleton
export class Job implements Runnable {
    static done: string = "";

    async run(): Promise<void> {
        await new Promise((resolve) => setTimeout(resolve, 50));
        if (Job.done === "fail") {
            throw new Error("the job failed");
        }
        Job.done += "ran ";
    }

    read(): string {
        return Job.done;
    }

    next(value: string): void {
        Job.done = value;
    }
}

@Singleton
export class Blocking implements Runnable {
    private done: string = "";

    @ExecuteOn("io")
    async run(): Promise<void> {
        await new Promise((resolve) => setTimeout(resolve, 50));
        this.done += "ran ";
    }

    @ExecuteOn("io")
    read(): string {
        return this.done;
    }
}

// hands back a stage of Java that fails
@Singleton
export class Failing implements Runnable {
    run(): Promise<void> {
        return CompletableFuture.failedFuture<void>(new IllegalStateException("the stage failed")) as unknown as Promise<void>;
    }
}

@Singleton
export class Made {
    // an object of the worker that makes it
    @ExecuteOn("narrow")
    fetcher(): Fetcher {
        return new Local();
    }
}

export class Local implements Fetcher {
    async fetch(name: string): Promise<string> {
        await new Promise((resolve) => setTimeout(resolve, 50));
        return `made ${name}`;
    }
}

@Singleton
export class Narrow implements Runnable, Fetcher {
    static done: string = "";
    private static other: Supplier<string> | null = null;

    @ExecuteOn("narrow")
    async run(): Promise<void> {
        await new Promise((resolve) => setTimeout(resolve, 50));
        await null;
        Narrow.done += "ran ";
    }

    @ExecuteOn("narrow")
    use(other: Supplier<string>): void {
        Narrow.other = other;
    }

    @ExecuteOn("narrow")
    async fetch(name: string): Promise<string> {
        await new Promise((resolve) => setTimeout(resolve, 50));
        return `${Narrow.other?.get() ?? Narrow.done}${name}`;
    }
}
'''
        Map<String, Object> properties = ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1, "micronaut.typescript.workers": 1,
                                          "micronaut.executors.narrow.type": "fixed", "micronaut.executors.narrow.n-threads": 1]
        ApplicationContext context = buildContext(source, properties, true)
        ApplicationContext other = buildContext(source, properties, true)
        def job = getBean(context, "app.Job")
        def loop = eventLoops(context).loops().first()
        List<Throwable> reported = new java.util.concurrent.CopyOnWriteArrayList<>()
        loop.onUncaughtError { reported << it }

        when: "a thread of Java runs it"
        (job as Runnable).run()

        then: "it has done its work"
        job.read() == "ran "

        when: "the event loop of another application does"
        eventLoops(other).loops().first().submit { (job as Runnable).run() }.get(10, java.util.concurrent.TimeUnit.SECONDS)

        then:
        job.read() == "ran ran "

        when: "the method runs in a worker"
        def blocking = getBean(context, "app.Blocking")
        (blocking as Runnable).run()

        then:
        blocking.read() == "ran "

        when: "the one thread of the executor calls the method, which awaits a timer"
        def narrow = getBean(context, "app.Narrow")
        java.util.concurrent.ExecutorService one = context.getBean(java.util.concurrent.ExecutorService, io.micronaut.inject.qualifiers.Qualifiers.byName("narrow"))
        String fetched = one.submit({ (narrow as Runnable).run(); (narrow as Fetcher).fetch("fetched") } as java.util.concurrent.Callable).get(10, java.util.concurrent.TimeUnit.SECONDS)

        then: "it runs what the method goes on with itself"
        fetched == "ran fetched"

        when: "that thread calls an object that a worker of the executor made"
        def made = getBean(context, "app.Made")
        String local = one.submit({ (made.fetcher() as Fetcher).fetch("there") } as java.util.concurrent.Callable).get(10, java.util.concurrent.TimeUnit.SECONDS)

        then:
        local == "made there"

        when: "the loop of another application calls the method, which calls that application"
        def theirs = getBean(other, "app.Job")
        narrow.use({ theirs.read() + "theirs " } as java.util.function.Supplier)
        String called = eventLoops(other).loops().first().submit { theirs.next("back "); (narrow as Fetcher).fetch("fetched") }.get(10, java.util.concurrent.TimeUnit.SECONDS)

        then: "the loop answers as it waits"
        called == "back theirs fetched"

        when: "the loop waits for another application, which runs an async method of the first once it has awaited"
        def asking = getBean(other, "app.Narrow")
        asking.use({ (job as Runnable).run(); "started " } as java.util.function.Supplier)
        String asked = loop.submit { (asking as Fetcher).fetch("fetched") }.get(10, java.util.concurrent.TimeUnit.SECONDS)

        then: "that is not waited for, since the loop does nothing later until it has its answer"
        asked == "started fetched"
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert job.read() == "ran ran ran "
        }

        when: "a method of the first that returns a value is called so"
        asking.use({ (narrow as Fetcher).fetch("back") } as java.util.function.Supplier)
        loop.submit { (asking as Fetcher).fetch("fetched") }.get(10, java.util.concurrent.TimeUnit.SECONDS)

        then: "the call says that it cannot give the value"
        Exception cannotWait = thrown()
        cannotWait.message.contains("nor what is called while an event loop waits for it")

        when: "the one worker of an executor waits so, and the method runs in that worker"
        narrow.use({ (asking as Fetcher).fetch("asked") } as java.util.function.Supplier)
        asking.use({ (narrow as Runnable).run(); "begun " } as java.util.function.Supplier)
        String byWorker = one.submit({ (narrow as Fetcher).fetch(" fetched") } as java.util.concurrent.Callable).get(10, java.util.concurrent.TimeUnit.SECONDS)

        then: "the worker does it once it is free"
        byWorker == "begun asked fetched"

        when: "an event loop of the application runs it, which cannot wait for itself"
        String before = loop.submit { (job as Runnable).run(); job.read() }.get(10, java.util.concurrent.TimeUnit.SECONDS)

        then: "it goes on"
        before == "ran ran ran "
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert job.read() == "ran ran ran ran "
        }

        when: "it fails"
        job.next("fail")
        (job as Runnable).run()

        then: "the thread that waited is told, and nobody else"
        Exception e = thrown()
        e.message.contains("the job failed")
        reported.empty

        when: "it fails on the loop"
        loop.submit { (job as Runnable).run() }.get(10, java.util.concurrent.TimeUnit.SECONDS)

        then: "it is reported"
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert reported*.message.any { it?.contains("the job failed") }
        }

        when: "a stage of Java that the method hands back fails there"
        def failing = getBean(context, "app.Failing")
        loop.submit { (failing as Runnable).run() }.get(10, java.util.concurrent.TimeUnit.SECONDS)

        then:
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert reported*.message.any { it?.contains("the stage failed") }
        }

        cleanup:
        other?.close()
        context?.close()
    }

    void "a thread that waits for an async method is told when the application closes: #where"() {
        given:
        ApplicationContext context = buildContext("""\
import { Singleton } from "java:jakarta.inject";
import { Runnable } from "java:java.lang";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { CompletableFuture } from "java:java.util.concurrent";

@Singleton
export class Endless implements Runnable {
    $marked
    $method
}
""", ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        def endless = getBean(context, "app.Endless")
        def waiting = new java.util.concurrent.CompletableFuture<Throwable>()
        Thread thread = Thread.ofPlatform().daemon().start {
            try {
                (endless as Runnable).run()
                waiting.complete(null)
            } catch (Throwable e) {
                waiting.complete(e)
            }
        }
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert thread.state == Thread.State.WAITING
        }

        when:
        context.close()

        then:
        waiting.get(20, java.util.concurrent.TimeUnit.SECONDS).message.contains("closed its JavaScript contexts")

        where:
        where                              | marked             | method
        "an event loop"                    | ""                 | 'async run(): Promise<void> { await new Promise(() => undefined); }'
        "a worker"                         | '@ExecuteOn("io")' | 'async run(): Promise<void> { await new Promise(() => undefined); }'
        "an event loop, for a Java future" | ""                 | 'run(): Promise<void> { return new CompletableFuture<void>() as unknown as Promise<void>; }'
    }

    void "an interface with a nested type named Required has its type to implement named Required\$"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { Tagged } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Labels implements Tagged.Required$ {
    tag(): string {
        return "ts";
    }
}

@Singleton
export class Needs implements Tagged.Required {
    need(): string {
        return "tests";
    }
}
'''
        ApplicationContext context = buildContext(source)
        def labels = getBean(context, "app.Labels")
        def needs = getBean(context, "app.Needs")

        expect: "the class that implements Required\$ is a Tagged, with its default method"
        labels instanceof Tagged
        !(labels instanceof Tagged.Required)
        labels.label() == "[ts]"

        and: "the class that implements the nested Java type is that type, not the interface around it"
        needs instanceof Tagged.Required
        !(needs instanceof Tagged)
        needs.need() == "tests"

        cleanup:
        context?.close()
    }

    void "of several Java methods of one name a class implements the abstract ones and overrides the one it writes"() {
        given:
        String source = '''\
import { Controller } from "java:io.micronaut.http.annotation";
import { Handled } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Controller
export class Handler implements Handled.Required {
    handle(value: string | number): string {
        return typeof value === "number" ? `number ${value}` : `name ${value}`;
    }

    echo(value: string): string {
        return `written in TypeScript for ${value}`;
    }
}
'''
        ApplicationContext context = buildContext(source)
        def handler = getBean(context, "app.Handler")
        def definition = context.getBeanDefinition(handler.getClass())
        String stub = buildStubSources("app", source)["app.Handler"]

        expect: "the one method stands for both that take one parameter, and the method Java wrote calls it"
        handler.all() == "name a, number 2, name bname b, written in TypeScript for 5, written in TypeScript for text"

        and: "the method Java wrote with other parameters is still a member of the bean, with its route"
        definition.findMethod("handle", String, int).get().stringValue(Get).get() == "/handled/{name}/{times}"

        and: "a method is the Java method its parameters are closest to: the one that takes a string, which Java wrote"
        stub.contains("public String echo(String value)")
        stub.contains("public String echo(Object value)")
        stub.contains("public String handle(String value)")
        stub.contains("public String handle(Integer number)")
        !stub.contains("handle(String name, int times)")

        cleanup:
        context?.close()
    }

    void "a class hands its own type parameter on to the Java interface it implements"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { Lookup } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

export class Kept<T> implements Lookup.Required<T> {
    constructor(protected readonly kept: T) {
    }

    find(id: string): T {
        return this.kept;
    }

    size(): int {
        return 1;
    }
}

@Singleton
export class Word extends Kept<string> {
    constructor() {
        super("word");
    }
}
'''
        ApplicationContext context = buildContext(source)
        def word = getBean(context, "app.Word")

        expect:
        word.find("1") == "word"
        word.summary() == "1 in all, the first is word"
        buildStubSources("app", source)["app.Kept"].contains("public T find(String id)")

        cleanup:
        context?.close()
    }

    void "a Java interface reaches a class through a TypeScript interface and a TypeScript superclass"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { Lookup } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

export interface Names extends Lookup.Required<string> {
    longest(): string;
}

export class Fixed implements Names {
    find(id: string): string {
        return `name ${id}`;
    }

    size(): int {
        return 2;
    }

    longest(): string {
        return "none";
    }
}

export interface Listed extends Lookup<string> {
}

@Singleton
export class Listed extends Fixed {
    describe(): string {
        return `listed: ${this.summary()}`;
    }
}
'''
        ApplicationContext context = buildContext(source)
        def listed = getBean(context, "app.Listed")

        expect: "Java finds the default method on it"
        listed.summary() == "2 in all, the first is name 0"
        context.getBeanDefinition(listed.getClass()).executableMethods.isEmpty()
        io.micronaut.typescript.annotation.processing.test.fixture.Lookup.isInstance(listed)

        and: "and so does the class itself, which the merged interface lets the compiler accept"
        listed.describe() == "listed: 2 in all, the first is name 0"

        cleanup:
        context.close()
    }

    void "a default method of a Java interface is called from Java and calls the TypeScript methods"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { Lookup } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Singleton
export class Names implements Lookup.Required<string> {
    find(id: string): string {
        return `name ${id}`;
    }

    size(): int {
        return 3;
    }
}
'''
        ApplicationContext context = buildContext(source)
        def names = getBean(context, "app.Names")

        expect:
        names.find("1") == "name 1"
        names.size() == 3
        names.summary() == "3 in all, the first is name 0"

        cleanup:
        context.close()
    }

    void "the framework implements the methods of a Java interface an abstract class declares again"() {
        given:
        String source = '''\
import { Lookup, Stub } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Stub
export abstract class Titles implements Lookup.Required<string> {
    abstract find(id: string): string;
    abstract size(): int;

    own(): string {
        return "own " + this.find("7");
    }
}
'''
        ApplicationContext context = buildContext(source)
        context.registerSingleton(new StubInterceptor())
        def titles = getBean(context, "app.Titles")

        expect:
        titles.find("1") == "find[1]"
        titles.size() == 1
        titles.summary() == "1 in all, the first is find[0]"
        titles.own() == "own find[7]"

        cleanup:
        context?.close()
    }

    void "the framework implements the methods of a Java interface the class is merged with"() {
        given:
        String source = '''\
import { Lookup, Stub } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export interface Titles extends Lookup<string> {
}

@Stub
export abstract class Titles {
    own(): string {
        return "own " + this.find("7") + " of " + this.size() + ": " + this.summary();
    }
}
'''
        ApplicationContext context = buildContext(source)
        context.registerSingleton(new StubInterceptor())
        def titles = getBean(context, "app.Titles")

        expect:
        titles.find("1") == "find[1]"
        titles.size() == 1
        titles.own() == "own find[7] of 1: 1 in all, the first is find[0]"

        cleanup:
        context?.close()
    }

    void "an annotation the sources declare is the class a Java method returns and the type argument of the interface"() {
        given:
        ApplicationContext context = buildContext('''\
import { AliasFor } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Singleton } from "java:jakarta.inject";
import { Marked } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";
import type { JavaClass } from "micronaut";

@Bindable
class NamedMembers {
    @AliasFor({ member: "name" })
    value?: string = "";

    @AliasFor({ member: "value" })
    name?: string = "";
}
export const Named = annotation(NamedMembers);

@Singleton
export class NamedBinder implements Marked<typeof Named> {
    getAnnotationType(): JavaClass<typeof Named> {
        return Named;
    }

    names(): string {
        return `${Named.getName()} ${Named.getSimpleName()}`;
    }
}
''', [:])
        def binder = getBean(context, "app.NamedBinder")

        expect: "the method returns the Java type of the annotation, which the interface is implemented for"
        binder instanceof Marked
        binder.annotationType.name == "app.Named"
        binder.annotationType.isAnnotation()
        binder.class.genericInterfaces.any { it.typeName == "${Marked.name}<app.Named>" }

        and: "an annotation of annotation types is written on the class that declares the members"
        binder.annotationType.isAnnotationPresent(Bindable)

        and: "the annotation answers what TypeScript may ask a class"
        binder.names() == "app.Named Named"

        cleanup:
        context?.close()
    }

    void "the members of an annotation that Java hands to TypeScript are read as Java reads them"() {
        given:
        java('''
package filtering;

import java.lang.annotation.Annotation;

public interface FilterFactory<A extends Annotation, T> {
    String create(A annotation, T of);
}
''', '''
package filtering;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
public @interface Limits {
    int value();

    String[] names() default {};

    Class<?> type() default Object.class;

    Level level() default Level.LOW;

    enum Level { LOW, HIGH }
}
''')
        ApplicationContext context = buildContext('''
import { FilterFactory, Limits } from "java:filtering";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { AnnotationOf, int } from "micronaut";

export const Range = annotation<{ from: int; to?: int }>();
export const Adults = annotation<{ value: string; tags?: string[]; range: typeof Range }>();

@Singleton
export class AdultsFactory implements FilterFactory<AnnotationOf<typeof Adults>, string> {
    create(annotation: AnnotationOf<typeof Adults>, of: string): string {
        const value: string = annotation.value();
        const tags: string[] = [...annotation.tags()];
        const from: int = annotation.range().from();
        // @ts-expect-error the annotation declares no such member
        annotation.missing;
        return `${of} ${value.toUpperCase()} ${tags.join("+")} ${from} ${annotation.annotationType().getSimpleName()}`;
    }
}

@Singleton
export class LimitsFactory implements FilterFactory<AnnotationOf<typeof Limits>, string> {
    create(annotation: AnnotationOf<typeof Limits>, of: string): string {
        const value: int = annotation.value();
        const names: string[] = Array.from(annotation.names());
        const level: Limits.Level = annotation.level();
        return `${of} ${value + 1} ${names.join("+")} ${annotation.type().getSimpleName()} ${level === Limits.Level.HIGH}`;
    }
}

@Singleton
@Adults({ value: "female", tags: ["a", "b"], range: Range({ from: 18 }) })
@Limits({ value: 2, names: ["x", "y"], type: String, level: Limits.Level.HIGH })
export class Marked {
}
''')
        def marked = getBeanDefinition(context, "app.Marked")
        def adults = getBean(context, "app.AdultsFactory")
        def limits = getBean(context, "app.LimitsFactory")
        Class<?> adultsType = context.classLoader.loadClass("app.Adults")
        Class<?> limitsType = context.classLoader.loadClass("filtering.Limits")

        expect:
        adults.create(marked.synthesize(adultsType), "p") == "p FEMALE a+b 18 Adults"
        limits.create(marked.synthesize(limitsType), "q") == "q 3 x+y String true"

        and: "the interface is implemented for the annotation"
        adults.class.genericInterfaces.any { it.typeName == "filtering.FilterFactory<app.Adults, java.lang.String>" }
        limits.class.genericInterfaces.any { it.typeName == "filtering.FilterFactory<filtering.Limits, java.lang.String>" }

        cleanup:
        context.close()
    }

    void "a method that returns an array of classes to Java does not return one class"() {
        given:
        java('''
package shelves;

public interface Sorted {
    Class<?>[] getTypes();

    default int count() {
        return getTypes().length;
    }
}
''')
        java('''
package shelves;

public class Shelf {
}
''')

        when:
        buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Shelf, Sorted } from "java:shelves";
import type { JavaClassOf } from "micronaut";

@Singleton
export class SortedShelf implements Sorted.Required {
    getTypes(): JavaClassOf<Shelf> { return Shelf; }
}
''', [:])

        then:
        def e = thrown(TypeScriptCompilationException)
        e.message.contains("Property 'getTypes' in type 'SortedShelf' is not assignable to the same property in base type")
    }

    void "a method that returns a class to Java returns one of TypeScript or a Java class that is imported"() {
        given:
        java('''
package shelves;

public interface Typed<T> {
    Class<T> getType();

    default String typeName() {
        return getType().getName();
    }
}
''')
        java('''
package shelves;

public interface OnlyTyped<T> {
    Class<T> getType();
}
''')
        java('''
package shelves;

public class Shelf {
}
''')
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { OnlyTyped, Shelf, Typed } from "java:shelves";
import type { JavaClassOf } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string) {}
}

@Singleton
export class TypedShelf implements Typed.Required<Shelf> {
    getType(): JavaClassOf<Shelf> { return Shelf; }
}

@Singleton
export class TypedBook implements OnlyTyped.Required<Book> {
    getType(): JavaClassOf<Book> { return Book; }
}
''', [:])
        def shelf = getBean(context, "app.TypedShelf")
        def book = getBean(context, "app.TypedBook")

        expect:
        shelf.type.is(context.classLoader.loadClass("shelves.Shelf"))
        shelf.typeName() == "shelves.Shelf"
        book.type.is(context.classLoader.loadClass("app.Book"))
        book.class.genericInterfaces.any { it.typeName == "shelves.OnlyTyped<app.Book>" }

        cleanup:
        context?.close()
    }

    void "javaInterface declares a Java interface that is a class where Java takes one"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Group } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { javaInterface } from "micronaut";
import type { JavaClass } from "micronaut";

export const Marker = javaInterface(Group);

@Singleton
export class Groups {
    group(): JavaClass {
        return Marker;
    }

    names(): string {
        return `${Marker.getName()} ${Marker.getSimpleName()}`;
    }
}
''', [:])
        def groups = getBean(context, "app.Groups")
        Class marker = context.classLoader.loadClass("app.Marker")

        expect: "the build wrote an interface without methods that extends the interfaces it was given"
        marker.isInterface()
        marker.interfaces as List == [Group]
        marker.declaredMethods.length == 0

        and: "the constant is that interface where Java takes a class, and answers what TypeScript may ask a class"
        groups.group().is(marker)
        groups.names() == "app.Marker Marker"

        cleanup:
        context?.close()
    }
}
