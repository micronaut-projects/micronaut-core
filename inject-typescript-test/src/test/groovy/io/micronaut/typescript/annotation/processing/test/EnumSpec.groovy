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

        and: "a Java object that takes what it is given by a type variable is given the number: nothing says it is a member"
        wardrobe.keep(level.HIGH) == "number true true"
        store.all() == [5]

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
