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
import io.micronaut.core.type.Argument
import io.micronaut.typescript.annotation.processing.test.fixture.StubInterceptor

/**
 * Methods a class inherits from a TypeScript class, as Micronaut and Java call them.
 */
class InheritedMethodSpec extends AbstractTypeScriptTypeElementSpec {

    void "executable methods of a generic superclass have the types of the subclass and are called"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export class Base<T> {
    constructor(protected readonly kept: T) {
    }

    @Executable
    value(): T {
        return this.kept;
    }

    @Executable
    echo(value: T): T {
        return value;
    }
}

@Singleton
export class Words extends Base<string> {
    constructor() {
        super("hello");
    }
}

@Singleton
export class Maybe extends Base<string | null> {
    constructor() {
        super(null);
    }
}

@Singleton
export class Lists extends Base<int[]> {
    constructor() {
        super([1, 2, 3]);
    }
}

@Singleton
export class Maps extends Base<Map<string, int>> {
    constructor() {
        super(new Map([["a", 1]]));
    }
}

@Singleton
export class Numbers extends Base<int> {
    constructor() {
        super(42);
    }
}

@Singleton
export class Flags extends Base<boolean> {
    constructor() {
        super(true);
    }
}
''')
        List<List<?>> expected = [
            ["Words", Argument.STRING, "hello"],
            ["Maybe", Argument.STRING, null],
            ["Lists", Argument.listOf(Integer), [1, 2, 3]],
            ["Maps", Argument.mapOf(String, Integer), [a: 1]],
            ["Numbers", Argument.of(Integer), 42],
            ["Flags", Argument.of(Boolean), true]
        ]

        expect:
        expected.each { name, type, result ->
            def definition = getBeanDefinition(context, "app." + name)
            def bean = getBean(context, "app." + name)
            def value = definition.findMethod("value").get()
            def echo = definition.executableMethods.find { it.methodName == "echo" }
            assert definition.executableMethods*.methodName.sort() == ["echo", "value"]
            assert value.returnType.asArgument() == type
            assert value.invoke(bean) == result
            assert echo.arguments[0] == Argument.of(type.type, "value", type.typeParameters)
            assert echo.invoke(bean, [result] as Object[]) == result
            assert bean.value() == result
        }

        cleanup:
        context.close()
    }

    void "a method of a generic superclass is advised as one of the class"() {
        given:
        ApplicationContext context = buildContext('''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Logged = annotation(Around);

@Singleton
@InterceptorBean(Logged)
export class LoggedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return `[${context.proceed()}]`;
    }
}

export class Base<T> {
    echo(value: T): T {
        return value;
    }
}

@Singleton
@Logged
export class Words extends Base<string> {
}

@Singleton
export class Caller {
    constructor(private readonly words: Words) {
    }

    call(): string {
        return this.words.echo("typescript");
    }
}
''')
        def words = getBean(context, "app.Words")

        expect:
        words.echo("java") == "[java]"
        context.classLoader.loadClass("app.Base").getMethod("echo", Object).invoke(words, "base") == "[base]"
        getBean(context, "app.Caller").call() == "[typescript]"

        cleanup:
        context.close()
    }

    void "a field, a property and a framework method whose type is a variable of the type that declares them"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Stub } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Engine {
    start(): string {
        return "started";
    }
}

export class Vehicle<E> {
    @Inject
    protected engine!: E;

    protected accepted: E | null = null;

    @Inject
    protected accept(engine: E): void {
        this.accepted = engine;
    }
}

@Singleton
export class Car extends Vehicle<Engine> {
    drive(): string {
        return this.engine.start() + " " + (this.accepted === this.engine);
    }
}

@Introspected
export class Holder<T> {
    value!: T;
    all: T[] = [];
}

@Introspected
export class WordHolder extends Holder<string> {
}

export interface Finder<T> {
    find(id: T): T;
}

@Stub
export abstract class Words implements Finder<string> {
    abstract find(id: string): string;
}

@Singleton
export class Reader {
    read(holder: WordHolder): string {
        return `${holder.value} ${holder.all.join("+")}`;
    }
}
''')
        context.registerSingleton(new StubInterceptor())
        def introspection = getIntrospection(context, "app.WordHolder")
        def holder = introspection.instantiate()

        when:
        introspection.getRequiredProperty("value", String).set(holder, "one")
        introspection.getRequiredProperty("all", List).set(holder, ["a", "b"])

        then:
        getBean(context, "app.Car").drive() == "started true"
        introspection.getRequiredProperty("value", String).get(holder) == "one"
        introspection.getRequiredProperty("all", List).asArgument().typeParameters[0].type == String
        holder.value == "one"
        getBean(context, "app.Reader").read(holder) == "one a+b"
        context.classLoader.loadClass("app.Finder").getMethod("find", Object).invoke(getBean(context, "app.Words"), "x") == "find[x]"

        cleanup:
        context.close()
    }

    void "a class binds a type variable of the class it extends to a number and overrides its methods"() {
        given:
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export abstract class Holder<T> {
    abstract value(): T;

    abstract next(value: T): T;

    describe(): any {
        return "holder";
    }

    first(): string {
        return `${this.value()} ${this.next(this.value())}`;
    }
}

@Singleton
export class IntHolder extends Holder<int> {
    value(): int {
        return 42;
    }

    next(value: int): int {
        return value + 1;
    }

    override describe(): int {
        return 1;
    }
}

export interface Source<T> {
    get(): T;
    put(value: T): void;
}

@Singleton
export class Numbers implements Source<number> {
    private held = 0.5;

    get(): number {
        return this.held;
    }

    put(value: number): void {
        this.held = value;
    }
}
''')
        def holder = getBean(context, "app.IntHolder")
        Class<?> base = context.classLoader.loadClass("app.Holder")
        Class<?> source = context.classLoader.loadClass("app.Source")

        expect:
        holder.value() == 42
        holder.next(1) == 2
        holder.describe() == 1
        holder.first() == "42 43"
        base.getMethod("value").invoke(holder) == 42
        base.getMethod("next", Object).invoke(holder, 5) == 6
        source.getMethod("get").invoke(getBean(context, "app.Numbers")) == 0.5d

        cleanup:
        context.close()
    }
}
