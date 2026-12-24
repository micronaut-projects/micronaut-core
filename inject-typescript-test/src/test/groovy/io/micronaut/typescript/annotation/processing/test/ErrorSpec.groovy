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
import io.micronaut.context.typescript.JsDataObject
import io.micronaut.context.typescript.JsError
import io.micronaut.context.typescript.JsEventLoop
import io.micronaut.typescript.annotation.processing.test.fixture.Failing
import io.micronaut.typescript.annotation.processing.test.fixture.Loader
import io.micronaut.typescript.annotation.processing.test.fixture.Thrower

import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * Errors of TypeScript as Java exceptions: the Java type the build writes for a class that extends {@code Error},
 * what Java receives when one is thrown, and what TypeScript receives when Java hands one back.
 */
class ErrorSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String STOCK = '''\
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export class OutOfStock extends Error {
    constructor(readonly sku: string, readonly wanted: int) {
        super(`no ${sku} left`);
        this.name = "OutOfStock";
    }
}

export class Discontinued extends OutOfStock {
    constructor(sku: string, readonly since: string) {
        super(sku, 0);
    }
}

class Hidden extends Error {
}

@Singleton
export class Stock {
    private last: Error | null = null;

    take(sku: string, wanted: int): string {
        this.last = new OutOfStock(sku, wanted);
        throw this.last;
    }

    retire(sku: string): string {
        throw new Discontinued(sku, "2024");
    }

    plain(): string {
        throw new RangeError("out of range");
    }

    hidden(): string {
        throw new Hidden("hidden away");
    }

    wrapped(): string {
        try {
            return this.take("axle", 1);
        } catch (e) {
            throw new Error("wrapped", { cause: e });
        }
    }

    async later(sku: string): Promise<string> {
        await Promise.resolve();
        throw new OutOfStock(sku, 2);
    }

    same(e: OutOfStock): string {
        return `${e instanceof OutOfStock} ${e === this.last} ${e.sku} ${e.wanted} ${e.message}`;
    }
}
'''

    void "an exported class that extends Error has a Java exception"() {
        when:
        Map<String, String> sources = buildStubSources("app", STOCK)

        then: "written like a data class, on top of the exception every error of TypeScript is"
        sources["app.OutOfStock"].contains("public class OutOfStock extends JsError implements JsDataObject")
        sources["app.OutOfStock"].contains('public OutOfStock(@JsonProperty("sku") String sku, @JsonProperty("wanted") int wanted)')
        sources["app.OutOfStock"].contains("public String getSku()")
        sources["app.OutOfStock"].contains("copy.micronautThrown(value);")
        sources["app.Discontinued"].contains("public class Discontinued extends OutOfStock")

        and: "with a bean that tells the run time an error of the class when one is thrown"
        sources["app.OutOfStockTargetTypeMapping"].contains("implements JsExceptionMapping<OutOfStock>")
        sources["app.OutOfStockTargetTypeMapping"].contains('JsConversions.isInstance(value, "/app/source.js", "OutOfStock")')

        and: "a class its module keeps to itself has none"
        !sources["app.Hidden"].contains("JsError")
        !sources.containsKey("app.HiddenTargetTypeMapping")
    }

    void "a class that extends Error and is not exported is pointed out"() {
        expect:
        buildWarnings("app", STOCK).findAll { it.contains("extends Error") } ==
            ["app/source.ts:17: The class [app.Hidden] extends Error, but its module does not export it, so Java sees an error of the class as any other error of TypeScript. " +
                 "Declare it with export to have Java catch and handle it by its type"]
    }

    void "a Java method that throws the exception of an error class hands TypeScript an error of the class"() {
        given:
        ApplicationContext context = buildContext(STOCK + '''
import type { Thrower } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Desk {
    constructor(private readonly thrower: Thrower, private readonly stock: Stock) {
    }

    private describe(e: unknown, thrown: unknown): string {
        return e instanceof OutOfStock ? `${e === thrown} ${e.sku} ${e.wanted} ${e.message}` : `not the class: ${e}`;
    }

    handedBack(): string {
        const thrown = new OutOfStock("widget", 3);
        try {
            return this.thrower.raise(thrown);
        } catch (e) {
            return this.describe(e, thrown);
        }
    }

    madeByJava(): string {
        try {
            return this.thrower.raiseNext();
        } catch (e) {
            return this.describe(e, null);
        }
    }

    throughJava(): string {
        try {
            return this.thrower.attempt(() => this.stock.take("axle", 1));
        } catch (e) {
            return this.describe(e, null);
        }
    }

    ofJava(): string {
        try {
            return this.thrower.raiseNext();
        } catch (e) {
            return `${e instanceof Error} ${e}`;
        }
    }

    caughtByHandler(): Promise<string> {
        const thrown = new OutOfStock("nut", 4);
        return (async () => this.thrower.raise(thrown))().catch((e) => this.describe(e, thrown));
    }

    rejectedByThen(): Promise<string> {
        const thrown = new OutOfStock("pin", 5);
        return (async () => this.thrower.raise(thrown))().then(() => "resolved", (e) => this.describe(e, thrown));
    }
}
''')
        Thrower thrower = new Thrower()
        context.registerSingleton(Thrower, thrower)
        def desk = getBean(context, "app.Desk")

        expect: "an error that Java was handed and throws is the error it was handed"
        desk.handedBack() == "true widget 3 no widget left"

        and: "a handler of a rejected promise is given the error too, as a catch block is"
        desk.caughtByHandler().get(5, TimeUnit.SECONDS) == "true nut 4 no nut left"
        desk.rejectedByThen().get(5, TimeUnit.SECONDS) == "true pin 5 no pin left"

        and: "one that TypeScript threw into a Java method that called it is the error that was thrown"
        desk.throughJava() == "false axle 1 no axle left"

        when: "Java created the exception"
        thrower.next = context.classLoader.loadClass("app.OutOfStock").newInstance("bolt", 1)

        then: "TypeScript catches a new error of the class, made by its constructor"
        desk.madeByJava() == "false bolt 1 no bolt left"

        when: "the exception is one of Java"
        thrower.next = new IllegalStateException("of Java")

        then: "it is the Java exception, which the engine shows as an error"
        desk.ofJava() == "true java.lang.IllegalStateException: of Java"

        cleanup:
        context?.close()
    }

    void "a method that declares a Java exception finds the error class it stands for with instanceof"() {
        given:
        ApplicationContext context = buildContext(STOCK + '''
import { IllegalStateException, RuntimeException, Throwable } from "java:java.lang";

export class SoldOut extends OutOfStock {
    readonly errors = ["sold", "out"];
}

export class Unrelated extends Error {
}

@Singleton
export class Clerk {
    constructor(private readonly stock: Stock) {
    }

    take(): void {
        this.stock.take("axle", 1);
    }

    describe(e: Throwable): string {
        if (e instanceof OutOfStock) {
            return `${e.sku} ${e.wanted} ${e.message} ${e.getMessage()} ${e instanceof SoldOut ? e.errors.join("+") : "in stock"}`;
        }
        return "not the class";
    }

    ofJavaScript(): string {
        const e: Error & { sku?: string } = new Unrelated("here");
        const before = e.sku;
        e.sku = "nut";
        return [before, Object.keys(e).join(), e.sku, e.hasOwnProperty("wanted"), String(e)].join(" ");
    }

    kinds(e: Throwable): string {
        return [e instanceof Error, e instanceof RuntimeException, e instanceof IllegalStateException, e instanceof Unrelated, e instanceof TypeError].join();
    }
}
''')
        def clerk = getBean(context, "app.Clerk")

        when: "TypeScript threw the error"
        clerk.take()

        then:
        RuntimeException thrown = thrown()
        clerk.describe(thrown) == "axle 1 no axle left no axle left in stock"
        clerk.kinds(thrown) == "true,true,false,false,false"

        when: "Java created the exception, here of a class that extends the one that is asked for"
        def created = context.classLoader.loadClass("app.SoldOut").newInstance("bolt", 2)

        then: "it has no message, which the constructor of the class makes"
        clerk.describe(created) == "bolt 2  null sold+out"
        clerk.kinds(created) == "true,true,false,false,false"

        and: "an error that never was one of Java is what it was"
        clerk.ofJavaScript() == " sku nut false Error: here"

        and: "an exception of Java is of no class of TypeScript"
        clerk.describe(new IllegalStateException("closed")) == "not the class"
        clerk.kinds(new IllegalStateException("closed")) == "true,true,true,false,false"

        cleanup:
        context?.close()
    }

    void "a checked exception of Java that TypeScript does not catch reaches the Java caller as itself"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import type { Failing, Loader } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Reader implements Loader {
    constructor(private readonly failing: Failing) {
    }

    load(name: string): string {
        return this.failing.failChecked(`no ${name}`);
    }

    async later(name: string): Promise<string> {
        await Promise.resolve();
        return this.failing.failChecked(`no ${name} later`);
    }

    caught(name: string): string {
        try {
            return this.failing.failChecked(name);
        } catch (e) {
            return `${e instanceof Error} ${(e as Error).message}`;
        }
    }
}
'''
        ApplicationContext context = buildContext(source)
        context.registerSingleton(Failing, new Failing())
        def reader = getBean(context, "app.Reader")
        Closure<Throwable> thrownBy = { Closure call ->
            try {
                call()
                return null
            } catch (Throwable e) {
                return e
            }
        }

        when: "the caller is a thread that is no event loop"
        Throwable elsewhere = thrownBy { reader.load("book") }

        then: "it catches the exception the Java method threw"
        elsewhere.class == IOException
        elsewhere.message == "no book"

        and: "with the frames of the TypeScript it passed through, by the line of the source, among its own"
        elsewhere.stackTrace[0].className == Failing.name
        elsewhere.stackTrace.findAll { it.className == "<js>" }.collect { "${it.methodName} ${it.fileName}:${it.lineNumber}".toString() } ==
            ["load app/source.ts:10"]

        when: "the caller is an event loop"
        Throwable onLoop = eventLoops(context).loops()[0].submit { thrownBy { reader.load("page") } }.get(5, TimeUnit.SECONDS)

        then:
        onLoop.class == IOException
        onLoop.message == "no page"

        when: "the caller holds the bean as the Java interface, which declares the exception"
        Throwable declared = thrownBy { (reader as Loader).load("shelf") }

        then:
        declared.class == IOException

        when: "an async method lets it out"
        reader.later("book").toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "the stage fails with it"
        ExecutionException later = thrown()
        later.cause.class == IOException
        later.cause.message == "no book later"

        and: "after an await too, it is given the frames of the TypeScript it passed through"
        later.cause.stackTrace.findAll { it.className == "<js>" }.collect { "${it.methodName} ${it.fileName}:${it.lineNumber}".toString() } ==
            ["later app/source.ts:15"]

        and: "TypeScript that catches it catches what it always did"
        reader.caught("caught") == "true caught"

        and: "the method of the Java type declares what the method it implements declares"
        buildStubSources("app", source)["app.Reader"].contains("public String load(String name) throws IOException")

        cleanup:
        context?.close()
    }

    void "a method declares the checked exceptions its documentation comment says it throws"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import type { IOException, IOException as ReadFailure } from "java:java.io";
import type { Failing } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export class Missing extends Error {
}

@Singleton
export class Store {
    constructor(private readonly failing: Failing) {
    }

    /**
     * Reads a book.
     *
     * @param name The name
     * @throws {IOException} where the book cannot be read
     * @throws {Missing} where there is no such book, which is no Java exception
     * @throws {IllegalStateException} which is not checked, and not imported
     */
    read(name: string): string {
        return this.failing.failChecked(`no ${name}`);
    }

    /**
     * @throws ReadFailure as TSDoc writes it, by the name the file gives it
     * @throws {java.sql.SQLException} by its qualified name
     * @throws java.util.concurrent.TimeoutException
     */
    find(name: string): string {
        return name;
    }

    /** Throws nothing a caller must catch. */
    plain(): string {
        return "plain";
    }
}
'''
        ApplicationContext context = buildContext(source)
        context.registerSingleton(Failing, new Failing())
        def store = getBean(context, "app.Store")
        String stub = buildStubSources("app", source)["app.Store"]

        expect: "the method of the Java type declares them, so a Java caller can catch them by their types"
        stub.contains("public String read(String name) throws IOException")
        stub.contains("public String find(String name) throws IOException, SQLException, TimeoutException")
        stub.contains("public String plain() {")

        when: "the exception is thrown"
        store.read("book")

        then: "it is the one the method declares"
        IOException thrown = thrown()
        thrown.message == "no book"

        cleanup:
        context?.close()
    }

    void "an error thrown in TypeScript is the Java exception of its class"() {
        given:
        ApplicationContext context = buildContext(STOCK)
        def stock = getBean(context, "app.Stock")
        Class<?> outOfStock = stock.class.classLoader.loadClass("app.OutOfStock")
        Closure<Throwable> thrownBy = { Closure call ->
            try {
                call()
                return null
            } catch (Throwable e) {
                return e
            }
        }

        when: "the caller is a thread that is no event loop"
        Throwable taken = thrownBy { stock.take("widget", 3) }

        then: "it catches the generated type, with the properties, the message and the name of the error"
        taken.class == outOfStock
        taken instanceof JsError
        taken instanceof JsDataObject
        taken.message == "no widget left"
        taken.name == "OutOfStock"
        taken.sku == "widget"
        taken.wanted == 3

        and: "and where it was created, by the line of the TypeScript that was written"
        taken.stackTrace.findAll { it.className == "<js>" }.collect { "${it.methodName} ${it.fileName}:${it.lineNumber}".toString() } ==
            ["OutOfStock app/source.ts:6", "take app/source.ts:25"]

        when: "the error is of a class that extends another"
        Throwable retired = thrownBy { stock.retire("gear") }

        then: "it is the type of its own class, and one of the class it extends"
        retired.class.name == "app.Discontinued"
        outOfStock.isInstance(retired)
        retired.since == "2024"
        retired.sku == "gear"

        when: "the error is of no class the build wrote a type for"
        Throwable plain = thrownBy { stock.plain() }
        Throwable hidden = thrownBy { stock.hidden() }

        then: "it is the exception every error of TypeScript is, and reads as JavaScript writes it"
        plain.class == JsError
        plain.message == "RangeError: out of range"
        plain.name == "RangeError"
        hidden.class == JsError
        hidden.message == "Hidden: hidden away"

        when: "an error names its cause"
        Throwable wrapped = thrownBy { stock.wrapped() }

        then: "the cause is the cause of the Java exception"
        wrapped.class == JsError
        wrapped.message == "Error: wrapped"
        wrapped.cause.class == outOfStock
        wrapped.cause.sku == "axle"

        when: "an async method throws"
        stock.later("bolt").toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "the stage fails with the same exception"
        ExecutionException later = thrown()
        later.cause.class == outOfStock
        later.cause.sku == "bolt"

        when: "Java hands the exception back on the loop it was thrown on"
        JsEventLoop loop = eventLoops(context).loops()[0]
        String same = loop.submit {
            try {
                stock.take("widget", 3)
            } catch (Throwable e) {
                return stock.same(e)
            }
        }.get(5, TimeUnit.SECONDS)

        then: "TypeScript receives the error that was thrown"
        same == "true true widget 3 no widget left"

        and: "one that Java created is a new error of the class, made by its constructor"
        stock.same(outOfStock.newInstance("bolt", 1)) == "true false bolt 1 no bolt left"

        cleanup:
        context?.close()
    }

    void "a Java exception that TypeScript catches is an Error to the compiler too"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Thrower } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { IllegalStateException } from "java:java.lang";

@Singleton
export class Catcher {
    constructor(private readonly thrower: Thrower) {
    }

    caught(): string {
        try {
            return this.thrower.raiseNext();
        } catch (e) {
            if (e instanceof IllegalStateException) {
                const error: Error = e;
                return `${e.message} ${e.name} ${error.message === e.getMessage()} ${typeof e.stack}`;
            }
            return "not caught as the Java class";
        }
    }
}
''')
        def thrower = new Thrower()
        thrower.setNext(new IllegalStateException("no ticket"))
        context.registerSingleton(Thrower, thrower)

        expect: "the declarations give it the message, name and stack the run time gives it"
        getBean(context, "app.Catcher").caught() == "no ticket java.lang.IllegalStateException true string"

        cleanup:
        context?.close()
    }
}
