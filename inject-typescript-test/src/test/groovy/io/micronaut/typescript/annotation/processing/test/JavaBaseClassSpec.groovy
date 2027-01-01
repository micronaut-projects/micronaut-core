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
import io.micronaut.http.annotation.Get
import io.micronaut.typescript.annotation.processing.test.fixture.Report

import java.util.concurrent.TimeUnit

/**
 * A TypeScript class that extends a Java class. JavaScript cannot extend a Java class: the Java type of the class
 * does, and the JavaScript object of each event loop is tied to the one Java object.
 */
class JavaBaseClassSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Controller } from "java:io.micronaut.http.annotation";
import { Report } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { JavaList } from "micronaut";

@Controller
export class Sales extends Report<string> {
    private readonly regions = ["north", "south"];

    constructor() {
        super();
    }

    lines(): JavaList<string> {
        return this.regions as unknown as JavaList<string>;
    }

    title(): string {
        return `${super.title()}, for sales`;
    }

    describe(): string {
        return `described: ${this.render()}`;
    }

    kindOfReport(): string {
        return Report.kind();
    }

    self(): Report<string> {
        return this;
    }
}

export class Quarterly extends Sales {
    title(): string {
        return `Quarterly. ${super.title()}`;
    }

    line(item: string): string {
        return `* ${item}`;
    }
}
'''

    void "a TypeScript class extends a Java class"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        def sales = getBean(context, "app.Sales")

        expect: "it is of the Java class, and Java calls the methods the class writes through the ones of the Java class"
        sales instanceof Report
        sales.render() == "Report by nobody, for sales: - north, - south"

        and: "the class calls a method it inherits, and names the Java class for a static method"
        sales.describe() == "described: Report by nobody, for sales: - north, - south"
        sales.kindOfReport() == "report"

        and: "the class returns itself as the Java class it extends, which is the Java object of the bean"
        sales.self().is(sales)

        and: "Micronaut injected the method of the Java class"
        sales.running()

        and: "the bean has one object, which a call from any event loop reaches"
        eventLoops(context).loops().collect { loop -> loop.submit { sales.describe() }.get(5, TimeUnit.SECONDS) }.unique() == ["described: Report by nobody, for sales: - north, - south"]

        cleanup:
        context.close()
    }

    void "a method of the Java class that takes varargs is given what a call passes beyond its fixed parameters"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Report } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { JavaList } from "micronaut";

@Singleton
export class Joined extends Report<string> {
    constructor() {
        super();
    }

    lines(): JavaList<string> {
        return [] as unknown as JavaList<string>;
    }

    calls(): string[] {
        return [
            this.joined("-", "a", "b", "c"),
            this.joined("-", "a"),
            this.joined("-", ...["a", "b"]),
            this.joined("x"),
            this.joined("-", "a", "b")
        ];
    }
}
''')
        def joined = getBean(context, "app.Joined")

        expect: "the arguments beyond the separator are the array, a spread array gives its items, and one argument is the other overload"
        joined.calls() as List == ["3: a-b-c", "1: a", "2: a-b", "one: x", "2: a-b"]

        cleanup:
        context.close()
    }

    void "a method of the Java class that takes varargs is found by its types where another overload takes as many arguments"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Crate } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Books extends Crate {
    calls(): string[] {
        const item = Crate.item("a");
        return [
            this.add(item),
            this.add(item, Crate.item("b")),
            this.add(),
            this.add(Crate.items("c", "d")),
            this.label("top", 7),
            this.label("top", 7, 8),
            this.label("top"),
            this.label("top", item),
            this.describe("one"),
            this.describe("one", "two"),
            this.describe(1),
            this.describe(Crate.texts() as any),
            this.firstOf(Crate.items("e", "f") as any).title(),
            this.firstOf("g"),
            this.last(item).title(),
            this.last(Crate.items("h", "i") as any).title(),
            this.pair("j", "k"),
            this.pair("j", "k", "l"),
            this.count(1),
            this.count(1, 2)
        ];
    }
}
''')
        def books = getBean(context, "app.Books")

        expect: "as Java chooses, which takes the overload without varargs wherever it fits"
        books.calls() as List == ["1 by one: a", "2 by one: a, b", "0 by one: ", "2 together: c, d", "top numbers [7]", "top numbers [7, 8]",
                                  "top numbers []", "top item a", "any one", "2 texts", "number 1", "3 texts",
                                  "e", "text g", "a", "2 items", "pair", "left and 2", "long 1", "ints 2"]

        cleanup:
        context.close()
    }

    void "an object TypeScript creates with new gives a method of the Java class that takes varargs what a call passes beyond its fixed parameters"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Report } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { JavaList } from "micronaut";

export class Joined extends Report<string> {
    constructor() {
        super();
    }

    lines(): JavaList<string> {
        return [] as unknown as JavaList<string>;
    }

    calls(): string[] {
        return [this.joined("-", "a", "b", "c"), this.joined("x")];
    }
}

@Singleton
export class Joiner {
    calls(): string[] {
        return new Joined().calls();
    }
}
''')
        def joiner = getBean(context, "app.Joiner")

        expect: "as for the object of a bean"
        joiner.calls() as List == ["3: a-b-c", "one: x"]

        cleanup:
        context.close()
    }

    void "a bean that extends a Java class has one object, so that what its injection method does to the Java object is done once"() {
        given:
        ApplicationContext context = buildContext('''\
import { BeanContext } from "java:io.micronaut.context";
import { Inject, Singleton } from "java:jakarta.inject";
import { Report } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int, JavaList } from "micronaut";

@Singleton
export class Counted extends Report<string> {
    private readonly seen: string[] = [];
    calls = 0;

    constructor() {
        super();
    }

    lines(): JavaList<string> {
        return this.seen as unknown as JavaList<string>;
    }

    @Inject
    register(context: BeanContext): void {
        this.calls++;
        this.seen.push("registered");
    }

    count(): int {
        return this.calls;
    }

    add(line: string): int {
        this.seen.push(line);
        return this.seen.length;
    }
}

@Singleton
export class User {
    constructor(private readonly counted: Counted) {
    }

    added(line: string): int {
        return this.counted.add(line);
    }
}
''')
        def counted = getBean(context, "app.Counted")
        def user = getBean(context, "app.User")
        def loops = eventLoops(context).loops()

        expect: "the injection method ran once, on the one object"
        counted.count() == 1

        and: "every loop reaches that object, directly or through the Java object of the bean, and sees what the others left"
        loops.collect { loop -> loop.submit { user.added("from " + loop.index()) }.get(5, TimeUnit.SECONDS) } == (2..loops.size() + 1).toList()
        counted.render().startsWith("Report by nobody: - registered, - from 0")

        cleanup:
        context.close()
    }

    void "a class has the members of the Java class it extends"() {
        given:
        def definition = buildBeanDefinition("app", "Sales", SOURCE)
        String stub = buildStubSources("app", SOURCE)["app.Sales"]

        expect: "a route of the Java class is a route of the controller"
        definition.findMethod("running").get().stringValue(Get).get() == "/report/running"
        definition.injectedMethods*.name == ["context"]

        and: "the Java type extends the Java class and calls its methods for the JavaScript object"
        stub.contains("public class Sales extends Report<String> implements JsBeanHolder")
        stub.contains("public String micronautSuper\$title() {")
        stub.contains("return super.title();")
        stub.contains("public String micronautSuper\$line(String argument0) {")
        stub.contains('.extending(this, ')
    }

    void "a class that extends a class which extends a Java class overrides through both"() {
        given:
        ApplicationContext context = buildContext(SOURCE + '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Yearly extends Quarterly {
}
''')
        def yearly = getBean(context, "app.Yearly")

        expect: "super goes through every class of TypeScript to the Java class, and a protected method is overridden"
        yearly.render() == "Quarterly. Report by nobody, for sales: * north, * south"

        cleanup:
        context.close()
    }

    void "the constructor of the Java class is passed what super() is passed: parameters of the constructor and literals"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Value } from "java:io.micronaut.context.annotation";
import { Labelled, Report } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { JavaList } from "micronaut";

@Singleton
export class Monthly extends Report<string> {
    constructor(@Value("${report.author:Sam}") author: string, @Value("${report.edition:3}") edition: number) {
        super(author, edition);
    }

    lines(): JavaList<string> {
        return ["north"] as unknown as JavaList<string>;
    }

    protected line(item: string): string {
        return `> ${item}, ${this.footer()}`;
    }
}

export class Fixed extends Monthly {
    constructor(readonly note: string) {
        super("Alex", 7);
    }
}

@Singleton
export class Noted extends Fixed {
    constructor() {
        super("noted");
    }

    notes(): string {
        return this.note;
    }
}

@Singleton
export class Named extends Labelled {
    constructor() {
        super("named in TypeScript");
    }
}
''', ["report.edition": 4])
        def monthly = getBean(context, "app.Monthly")
        def noted = getBean(context, "app.Noted")

        expect: "a value of the configuration reaches the Java class, a number as the int its constructor takes"
        monthly.render() == "Report by Sam: > north, edition 4"

        and: "a protected method is overridden, and one the class inherits is called"
        monthly.line("south") == "> south, edition 4"

        and: "a class in between hands on what the class that extends it passes"
        noted.render() == "Report by Alex: > north, edition 7"
        noted.notes() == "noted"

        and: "Micronaut injected the field of the Java class"
        monthly.fieldInjected()

        and: "a literal reaches a class that has a constructor without parameters too"
        getBean(context, "app.Named").label() == "named in TypeScript"

        cleanup:
        context.close()
    }

    void "the constructor of the Java class takes a list whose type arguments have a wildcard inside"() {
        given:
        java('''
package challenge;

import io.micronaut.http.HttpRequest;
import jakarta.inject.Singleton;
import java.util.List;

public abstract class Handler {
    private final List<Challenge<HttpRequest<?>>> challenges;

    protected Handler(List<Challenge<HttpRequest<?>>> challenges) {
        this.challenges = challenges;
    }

    public String names() {
        return String.join(",", challenges.stream().map(Challenge::name).toList());
    }

    public interface Challenge<T> {
        String name();
    }

    @Singleton
    public static class Basic implements Challenge<HttpRequest<?>> {
        @Override
        public String name() {
            return "basic";
        }
    }
}
''')
        ApplicationContext context = buildContext('''\
import { HttpRequest } from "java:io.micronaut.http";
import { Singleton } from "java:jakarta.inject";
import { Handler } from "java:challenge";

@Singleton
export class MyHandler extends Handler {
    constructor(challenges: Handler.Challenge<HttpRequest<any>>[]) {
        super(challenges);
    }
}
''', [:], true)

        expect:
        getBean(context, "app.MyHandler").names() == "basic"

        cleanup:
        context.close()
    }

    void "data a method of the Java class returns arrives as an object of its TypeScript class"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Report } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { JavaList } from "micronaut";

@Introspected
export class Entry {
    constructor(readonly label: string) {
    }

    loud(): string {
        return this.label.toUpperCase();
    }
}

@Singleton
export class Entries extends Report<Entry> {
    lines(): JavaList<Entry> {
        return [new Entry("north"), new Entry("south")] as unknown as JavaList<Entry>;
    }

    loudest(): string {
        return this.first().loud();
    }
}
''')

        expect:
        getBean(context, "app.Entries").loudest() == "NORTH"

        cleanup:
        context.close()
    }

    void "TypeScript creates an object of a class that extends a Java class with new"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Report } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { JavaList } from "micronaut";

export class Memo extends Report<string> {
    readonly early: string;

    constructor(private readonly text: string, author: string) {
        super(author, 2);
        this.early = this.title();
    }

    lines(): JavaList<string> {
        return [this.text] as unknown as JavaList<string>;
    }
}

export class Urgent extends Memo {
    constructor(text: string) {
        super(text, "Kim");
    }

    title(): string {
        return `URGENT. ${super.title()}`;
    }
}

@Singleton
export class Memos {
    write(text: string, author: string): Memo {
        return new Memo(text, author);
    }

    urgent(text: string): Memo {
        return new Urgent(text);
    }

    read(memo: Memo): string {
        return `${memo.early} / ${memo.render()}`;
    }
}
''')
        def memos = getBean(context, "app.Memos")

        when:
        def memo = memos.write("hello", "Sam")

        then: "Java is given the Java object that was created for it, with what its constructor passed to super()"
        memo instanceof Report
        memo.getClass().name == "app.Memo"
        memo.render() == "Report by Sam: - hello"

        and: "the object had its Java object as soon as it had called super(), and is the object it was when handed back"
        memos.read(memo) == "Report by Sam / Report by Sam: - hello"

        and: "a class that extends such a class hands on what the Java class takes"
        memos.urgent("now").getClass().name == "app.Urgent"
        memos.read(memos.urgent("now")) == "URGENT. Report by Kim / URGENT. Report by Kim: - now"

        cleanup:
        context.close()
    }

    void "what a Java class cannot be extended for is said by the build"() {
        when:
        buildContext("""
import { Singleton } from "java:jakarta.inject";
import { ${type} } from "java:${from}";

@Singleton
export class Mine extends ${type}${arguments} {
    constructor() {
        super(${passed});
    }
}
""")

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        type       | from                                                             | arguments          | passed    | message
        "Labelled" | "io.micronaut.typescript.annotation.processing.test.fixture"     | ""                 | '"mine".toUpperCase()' | "has to be a parameter of the constructor or a literal"
        "Sealed"   | "io.micronaut.typescript.annotation.processing.test.fixture"     | ""                 | ""        | "which is final"
    }
}
