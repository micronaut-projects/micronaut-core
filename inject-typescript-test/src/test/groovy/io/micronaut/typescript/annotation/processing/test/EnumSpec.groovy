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
import io.micronaut.context.RuntimeBeanDefinition
import io.micronaut.context.typescript.JsEnum
import io.micronaut.core.type.Argument
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.EnumElement
import io.micronaut.typescript.annotation.processing.test.fixture.Store

import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * An {@code enum} of TypeScript is a Java enum. A member is a string or a number in JavaScript and a constant in
 * Java, so it is converted wherever it passes from one to the other.
 */
class EnumSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String WARDROBE = '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Store } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export enum Size {
    SMALL = "small",
    LARGE = "large"
}

export enum Level {
    LOW,
    HIGH = 5,
    TOP
}

export enum Ratio {
    HALF = 0.5,
    DOUBLE = HALF * 4
}

@Introspected
export class Shirt {
    constructor(readonly size: Size, readonly levels: Level[], private readonly spare: Size | null) {
    }

    isLarge(): boolean {
        return this.size === Size.LARGE;
    }
}

@Singleton
export class Wardrobe {
    constructor(private readonly store: Store<Level>) {
    }

    describe(size: Size, level: Level): string {
        return `${typeof size} ${size === Size.LARGE} ${typeof level} ${level === Level.TOP}`;
    }

    next(level: Level): Level {
        return level === Level.LOW ? Level.HIGH : Level.TOP;
    }

    twice(ratio: Ratio): Ratio {
        return ratio === Ratio.HALF ? Ratio.DOUBLE : Ratio.HALF;
    }

    all(): Size[] {
        return [Size.SMALL, Size.LARGE];
    }

    large(sizes: Size[]): number {
        return sizes.filter(size => size === Size.LARGE).length;
    }

    maybe(size: Size | null): Size | null {
        return size;
    }

    async later(size: Size): Promise<Size> {
        await Promise.resolve();
        return size === Size.SMALL ? Size.LARGE : Size.SMALL;
    }

    counts(sizes: Size[]): Map<Size, number> {
        const counts = new Map<Size, number>();
        sizes.forEach(size => counts.set(size, (counts.get(size) ?? 0) + 1));
        return counts;
    }

    count(counts: Map<Size, number>): number {
        return counts.get(Size.LARGE) ?? -1;
    }

    stock(): Record<Size, number> {
        return { small: 1, large: 2 };
    }

    stocked(stock: Record<Size, number>): number {
        return stock[Size.LARGE];
    }

    shirt(size: Size): Shirt {
        return new Shirt(size, [Level.TOP, Level.LOW], Size.SMALL);
    }

    check(shirt: Shirt): string {
        return `${shirt.size === Size.LARGE} ${shirt.levels.map(level => level === Level.TOP).join(",")} ${shirt.isLarge()}`;
    }

    keep(level: Level): string {
        const saved = this.store.save(level);
        return `${typeof saved} ${saved === level} ${this.store.all().get(0) === level}`;
    }

    invalid(): Size {
        return "medium" as Size;
    }
}
'''

    void "the Java enum keeps the value each member has in JavaScript"() {
        when:
        Map<String, String> sources = buildStubSources("app", WARDROBE)
        ClassLoader classLoader = buildTypeScriptClassLoader("app", WARDROBE)

        then: "the enum says what a member is in JavaScript, and finds the constant of a value"
        sources["app.Size"].contains("public enum Size implements JsEnum")
        sources["app.Size"].contains('SMALL("small")')
        sources["app.Size"].contains("public static Size fromPolyglotValue(Value value)")

        and: "a string where the member is one, and a number where the compiler counted or worked it out"
        values(classLoader, "app.Size") == [SMALL: "small", LARGE: "large"]
        values(classLoader, "app.Level") == [LOW: 0, HIGH: 5, TOP: 6]
        values(classLoader, "app.Ratio") == [HALF: 0.5d, DOUBLE: 2]

        and: "a bean tells the run time how a Java method that declares the enum is handed a member"
        sources["app.SizeTargetTypeMapping"].contains("implements JsEnumMapping<Size>")

        and: "the value is what JSON says, what the constant is as a string, and what a piece of text is converted from"
        sources["app.Size"].contains("@Serdeable")
        sources["app.Size"].contains("@JsonValue")
        sources["app.Size"].contains("public String jsValue()")
        sources["app.Level"].contains("public Integer jsValue()")
        sources["app.Ratio"].contains("public Number jsValue()")
        sources["app.SizeTypeConverter"].contains("implements TypeConverter<CharSequence, Size>")
        classLoader.loadClass("app.Size").LARGE.toString() == "large"
        classLoader.loadClass("app.Level").TOP.toString() == "6"
    }

    void "a member written as a name of TypeScript is a constant written as one of Java"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";

export enum Wrapping {
    Plain = "plain",
    GiftBox = "gift-box",
    DHLParcel = "parcel",
    recycled = "recycled",
    RUSH_2 = "rush"
}

@Singleton
export class Wrapper {
    next(wrapping: Wrapping): Wrapping {
        return wrapping === Wrapping.Plain ? Wrapping.GiftBox : Wrapping.Plain;
    }
}
'''

        when:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", source)
        ApplicationContext context = buildContext(source)
        Class<?> wrapping = context.classLoader.loadClass("app.Wrapping")
        def wrapper = context.getBean(context.classLoader.loadClass("app.Wrapper"))

        then: "each word of the name is a word of the constant, and the value is what it was"
        values(classLoader, "app.Wrapping") == [PLAIN: "plain", GIFT_BOX: "gift-box", DHLPARCEL: "parcel", RECYCLED: "recycled", RUSH_2: "rush"]

        and: "the constant is the member where the application runs"
        wrapper.next(wrapping.PLAIN) == wrapping.GIFT_BOX
        wrapper.next(wrapping.GIFT_BOX) == wrapping.PLAIN

        cleanup:
        context?.close()
    }

    void "a Java enum that may be null is an enum still"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import type { TimeUnit } from "java:java.util.concurrent";

export enum Size {
    SMALL = "s",
    LARGE = "l"
}

@Singleton
export class Units {
    async unit(): Promise<TimeUnit | null> {
        return null;
    }
}
'''

        when:
        Map<String, Object> unit = buildClassElement("app", source, "Units") { ClassElement units ->
            ClassElement promised = units.getEnclosedElement(ElementQuery.ALL_METHODS.named("unit")).get().genericReturnType.firstTypeArgument.get()
            [name: promised.name, isEnum: promised instanceof EnumElement, nullable: promised.isNullable()]
        }

        then: "the use that may give null is marked so, and is the enum"
        unit == [name: TimeUnit.name, isEnum: true, nullable: true]
    }

    void "two members that are one constant of Java fail the build"() {
        when:
        buildStubSources("app", '''\
export enum Size {
    Small = "s",
    SMALL = "S"
}
''')

        then:
        RuntimeException e = thrown()
        e.message.contains("The enum [app.Size] has members that Java cannot tell apart")
        e.message.contains("[Small] the same constant as another member")
        // said at the enum, in the source that declares it
        e.message.contains("app/source.ts:")
    }

    void "a member in the configuration and in JSON is its value"() {
        given:
        ApplicationContext context = buildContext('''\
import { Value } from "java:io.micronaut.context.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";

export enum Size {
    SMALL = "small",
    LARGE = "extra-large"
}

export enum Level {
    LOW,
    HIGH = 5
}

export const enum Flag {
    ON = "on",
    OFF = "off"
}

@Serdeable
export class Shirt {
    constructor(readonly size: Size, readonly level: Level, readonly flags: Set<Flag>) {
    }
}

@Singleton
export class Wardrobe {
    @Value("${wardrobe.size}")
    private readonly preferred!: Size;

    @Value("${wardrobe.level}")
    private readonly level!: Level;

    @Value("${wardrobe.fallback:SMALL}")
    private readonly fallback!: Size;

    configured(): string {
        return `${this.preferred === Size.LARGE} ${this.level === Level.HIGH} ${this.fallback === Size.SMALL}`;
    }

    shirt(): Shirt {
        return new Shirt(this.preferred, this.level, new Set([Flag.ON]));
    }

    flagged(flags: Set<Flag>): Flag[] {
        return [...flags].filter(flag => flag === Flag.OFF);
    }
}
''', ["wardrobe.size": "extra-large", "wardrobe.level": "5"], true)
        CompiledIntrospections.register(context)
        Class<?> flag = context.classLoader.loadClass("app.Flag")
        def wardrobe = getBean(context, "app.Wardrobe")
        def mapper = context.getBean(io.micronaut.json.JsonMapper)

        expect: "a value of the configuration is converted by the value of the member, or by the name of the constant"
        wardrobe.configured() == "true true true"

        and: "a const enum is an enum, and a Set of members a set of constants, in both directions"
        wardrobe.shirt().flags == [flag.ON] as Set
        wardrobe.flagged([flag.OFF, flag.ON] as Set) == [flag.OFF]

        and: "JSON says the value, and is read by it"
        new String(mapper.writeValueAsBytes(wardrobe.shirt())) == '{"size":"extra-large","level":5,"flags":["on"]}'
        mapper.readValue('{"size":"small","level":0,"flags":["off","on"]}', context.classLoader.loadClass("app.Shirt")).with {
            [it.size.name(), it.level.name(), it.flags*.name() as Set]
        } == ["SMALL", "LOW", ["OFF", "ON"] as Set]

        cleanup:
        context?.close()
    }

    void "an alias of a union of string literals is an enum to Java"() {
        given:
        String source = '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";

export type Mode = "fast" | "slow" | "very-slow" | "stepByStep";

type Unused = "on" | "off";

type Ambiguous = "a-b" | "a+b";

@Serdeable
export class Job {
    constructor(readonly mode: Mode, readonly after: Mode | null) {
    }
}

@Singleton
export class Runner {
    describe(mode: Mode): string {
        return `${typeof mode} ${mode === "very-slow"}`;
    }

    next(mode: Mode): Mode {
        return mode === "fast" ? "slow" : "stepByStep";
    }

    job(mode: Mode): Job {
        return new Job(mode, null);
    }

    all(): Mode[] {
        return ["fast", "slow"];
    }

    pick(value: Ambiguous): Ambiguous {
        return value;
    }

    other(): Mode {
        return "medium" as Mode;
    }
}
'''

        when:
        Map<String, String> sources = buildStubSources("app", source)

        then: "it is an enum with a constant for every value, named as Java names a constant"
        sources["app.Mode"].contains("public enum Mode implements JsEnum")
        sources["app.Mode"].contains('FAST("fast")')
        sources["app.Mode"].contains('VERY_SLOW("very-slow")')
        sources["app.Mode"].contains('STEP_BY_STEP("stepByStep")')
        sources["app.Runner"].contains("public Mode next(Mode mode)")

        and: "it has no Java type until a signature names it"
        !sources.containsKey("app.Unused")

        and: "values that would be one constant are strings"
        !sources.containsKey("app.Ambiguous")
        sources["app.Runner"].contains("public String pick(String value)")

        when:
        ApplicationContext context = buildContext(source, [:], true)
        CompiledIntrospections.register(context)
        Class<?> mode = context.classLoader.loadClass("app.Mode")
        def runner = getBean(context, "app.Runner")
        def mapper = context.getBean(io.micronaut.json.JsonMapper)

        then: "TypeScript is handed the string, and Java the constant"
        runner.describe(mode.VERY_SLOW) == "string true"
        runner.next(mode.FAST).is(mode.SLOW)
        runner.next(mode.SLOW).is(mode.STEP_BY_STEP)
        runner.all() == [mode.FAST, mode.SLOW]

        and: "JSON says the value"
        new String(mapper.writeValueAsBytes(runner.job(mode.VERY_SLOW))) == '{"mode":"very-slow"}'
        mapper.readValue('{"mode":"stepByStep","after":"fast"}', context.classLoader.loadClass("app.Job")).with { [it.mode, it.after] } == [mode.STEP_BY_STEP, mode.FAST]

        when: "TypeScript returns a string that the union does not have"
        runner.other()

        then:
        IllegalArgumentException refused = thrown()
        refused.message.contains("medium")

        cleanup:
        context?.close()
    }

    void "a member whose value the compiler does not know is warned about"() {
        when:
        List<String> warnings = buildWarnings("app", '''\
export enum Length {
    SHORT = "ab".length,
    LONG = 10
}
''')

        then:
        warnings.findAll { it.contains("app.Length") }.size() == 1
        warnings.any { it.contains("The member [SHORT] of the enum [app.Length] has a value the compiler works out only when the application runs") && it.contains("source.ts:") }
    }

    void "a constant is the value of the member in TypeScript, and a member is the constant in Java"() {
        given:
        ApplicationContext context = buildContext(WARDROBE, [:])
        Class<?> size = context.classLoader.loadClass("app.Size")
        Class<?> level = context.classLoader.loadClass("app.Level")
        Class<?> ratio = context.classLoader.loadClass("app.Ratio")
        Store store = new Store()
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(Argument.of(Store, level), { store } as Supplier).singleton(true).build())
        def wardrobe = getBean(context, "app.Wardrobe")

        expect: "TypeScript is handed the string or the number, which is the member"
        wardrobe.describe(size.LARGE, level.TOP) == "string true number true"

        and: "and Java the constant, of a number as of a string"
        wardrobe.next(level.LOW).is(level.HIGH)
        wardrobe.next(level.HIGH).is(level.TOP)
        wardrobe.twice(ratio.HALF).is(ratio.DOUBLE)
        wardrobe.later(size.SMALL).toCompletableFuture().get(10, TimeUnit.SECONDS).is(size.LARGE)

        and: "no value is none"
        wardrobe.maybe(null) == null
        wardrobe.maybe(size.SMALL).is(size.SMALL)

        and: "what holds members holds constants, in both directions: a list, and a Map by its keys"
        wardrobe.all() == [size.SMALL, size.LARGE]
        wardrobe.large([size.LARGE, size.SMALL, size.LARGE]) == 2
        wardrobe.counts([size.LARGE, size.SMALL, size.LARGE]) == [(size.LARGE): 2.0d, (size.SMALL): 1.0d]
        wardrobe.count([(size.LARGE): 3.0d]) == 3

        and: "an object used as a map has the members as the names of its properties, which are strings to Java"
        wardrobe.stocked([large: 4.0d, small: 1.0d]) == 4
        wardrobe.stock() == [small: 1.0d, large: 2.0d]

        cleanup:
        context?.close()
    }

    void "a data class keeps constants, and a Java object is given them"() {
        given:
        ApplicationContext context = buildContext(WARDROBE, [:])
        Class<?> size = context.classLoader.loadClass("app.Size")
        Class<?> level = context.classLoader.loadClass("app.Level")
        Store store = new Store()
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(Argument.of(Store, level), { store } as Supplier).singleton(true).build())
        def wardrobe = getBean(context, "app.Wardrobe")

        when:
        def shirt = wardrobe.shirt(size.LARGE)

        then: "the properties of the Java bean are constants"
        shirt.size.is(size.LARGE)
        shirt.levels == [level.TOP, level.LOW]

        and: "which are members again when the bean goes back, and in a method Java calls on it"
        wardrobe.check(shirt) == "true true,false true"
        shirt.isLarge()

        and: "a bean that Java created is handed over the same way"
        wardrobe.check(context.classLoader.loadClass("app.Shirt").newInstance(size.SMALL, [level.TOP], null)) == "false true false"

        and: "a Java object that takes what it is given by a type variable is given the constant its type names, and returns the member"
        wardrobe.keep(level.HIGH) == "number true true"
        store.all() == [level.HIGH]
        store.first().is(level.HIGH)

        cleanup:
        context?.close()
    }

    void "a value that is no member of the enum is refused"() {
        given:
        ApplicationContext context = buildContext(WARDROBE, [:])
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(Argument.of(Store, context.classLoader.loadClass("app.Level")), { new Store() } as Supplier)
            .singleton(true).build())

        when:
        getBean(context, "app.Wardrobe").invalid()

        then:
        IllegalArgumentException refused = thrown()
        refused.message.contains("medium")
        refused.message.contains("app.Size")

        cleanup:
        context?.close()
    }

    private static Map<String, Object> values(ClassLoader classLoader, String name) {
        return classLoader.loadClass(name).enumConstants.collectEntries { [(it.name()): ((JsEnum) it).jsValue()] }
    }
}
