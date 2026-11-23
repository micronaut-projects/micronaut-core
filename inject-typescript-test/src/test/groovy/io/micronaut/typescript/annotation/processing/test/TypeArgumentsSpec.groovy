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
import io.micronaut.core.type.GenericPlaceholder
import io.micronaut.inject.BeanDefinition

import java.util.function.Function

/**
 * The type arguments of the supertypes of a class, of what a method returns and of what a factory makes.
 */
class TypeArgumentsSpec extends AbstractTypeScriptTypeElementSpec {

    private static List<String> variableNames(List<Argument<?>> arguments) {
        return arguments.collect { it instanceof GenericPlaceholder ? it.variableName : null }
    }

    void "the type arguments of a supertype: #description"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "Test", '''
import { Singleton } from "java:jakarta.inject";
import { Function, Supplier } from "java:java.util.function";
import { Comparable } from "java:java.lang";
import type { int, long } from "micronaut";

''' + source)

        expect:
        expected.every { String name, List<Class<?>> types -> definition.getTypeArguments(name)*.type == types }
        definition.getTypeArguments(Function)*.name == (expected.containsKey(Function.name) ? ["T", "R"] : [])

        where:
        description                      | expected                                                                                  | source
        "an inherited interface"         | [(Function.name): [String, Integer]]                                                      | '''
export interface Foo extends Function.Required<string, int> {
}

@Singleton
export class Test implements Foo {
    apply(value: string): int {
        return 10;
    }
}
'''
        "through two interfaces"         | [(Function.name): [String, Integer], "app.Foo": [Integer]]                                | '''
export interface Foo<T> extends Function.Required<string, T> {
}

export interface Bar extends Foo<int> {
}

@Singleton
export class Test implements Bar {
    apply(value: string): int {
        return 10;
    }
}
'''
        "a superclass that implements"   | [(Function.name): [String, Integer]]                                                      | '''
export abstract class Foo implements Function.Required<string, int> {
    abstract apply(value: string): int;
}

@Singleton
export class Test extends Foo {
    apply(value: string): int {
        return 10;
    }
}
'''
        "a superclass"                   | ["app.Foo": [String, Integer]]                                                            | '''
export abstract class Foo<T, R> {
    abstract apply(value: T): R;
}

@Singleton
export class Test extends Foo<string, int> {
    apply(value: string): int {
        return 10;
    }
}
'''
        "a chain"                        | ["app.ChainB": [Boolean], "app.ChainC": [Boolean, Double, Integer], "app.ChainD": [Boolean, Double, String, Integer], "app.ChainE": [Boolean, Double, String, Long]] | '''
export interface ChainE<A, B, C, D> {
    e(a: A, b: B, c: C, d: D): void;
}

export interface ChainD<A, B, C, E> extends ChainE<A, B, C, long> {
    d(e: E): void;
}

export abstract class ChainC<A, B, E> implements ChainD<A, B, string, E> {
    e(a: A, b: B, c: string, d: long): void {
    }

    d(e: E): void {
    }
}

export class ChainB<A> extends ChainC<A, number, int> {
}

@Singleton
export class Test extends ChainB<boolean> {
}
'''
        "an exception handler"           | ["app.Handler": [IllegalStateException, Supplier_]]                                       | '''
import { IllegalStateException } from "java:java.lang";

export interface Handler<T extends Error, R> {
    handle(request: string, exception: T): R | null;
}

@Singleton
export class Test implements Handler<IllegalStateException, Supplier<string>> {
    handle(request: string, exception: IllegalStateException): Supplier<string> | null {
        return null;
    }
}
'''
    }

    private static final Class<?> Supplier_ = java.util.function.Supplier

    void "the keys of the type arguments name the whole hierarchy, also of a class that is advised"() {
        given:
        String source = '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import type { int, long } from "micronaut";
import { annotation } from "micronaut";

export const Mutating = annotation(Around);

@Singleton
@InterceptorBean(Mutating)
export class MutatingInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

export interface Repo<T> {
    find(id: T): void;
}

export interface Marker {
    mark(): void;
}

export abstract class Base<X> implements Marker {
    mark(): void {
    }

    of(value: X): void {
    }
}

@Singleton
export class BothRepo extends Base<long> implements Repo<string> {
    find(id: string): void {
    }
}

export abstract class NumberRepo<X extends number> implements Repo<X> {
    find(id: X): void {
    }
}

@Singleton
export class IntRepo extends NumberRepo<int> {
}

@Singleton
export class ProxiedRepo implements Repo<int> {
    find(id: int): void {
    }

    @Mutating
    hello(name: string): string {
        return name;
    }
}

export class UserRepo<T> {
    repo(): Repo<T> | null {
        return null;
    }
}

@Singleton
@Mutating
export class ProxiedUserRepo extends UserRepo<string> {
    hello(): string {
        return "hello";
    }
}
'''
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", source)
        // what is written for the Java type of every class holds the JavaScript object
        def keys = { BeanDefinition<?> definition -> definition.typeArgumentKeys.findAll { !it.startsWith("io.micronaut.context.typescript.") }.collect { it.substring(it.lastIndexOf('.') + 1) } as Set }
        def both = definitions['$BothRepo$Definition']
        def intRepo = definitions['$IntRepo$Definition']
        def proxied = definitions.find { it.key.startsWith('$ProxiedRepo$Definition$Intercepted') }.value

        expect:
        keys(both) == ["BothRepo", "Base", "Marker", "Repo"] as Set
        both.getTypeArguments("app.Repo")*.type == [String]
        both.getTypeArguments("app.Base")*.type == [Long]
        both.getTypeArguments("app.Marker").isEmpty()
        both.getTypeArguments("app.BothRepo").isEmpty()
        both.typeArgumentKeys.every { both.getTypeArguments(both.beanType.classLoader.loadClass(it)) == both.getTypeArguments(it) }

        and: "an argument bound at an intermediate type"
        keys(intRepo) == ["IntRepo", "NumberRepo", "Repo"] as Set
        intRepo.getTypeArguments("app.Repo")*.type == [Integer]
        intRepo.getTypeArguments("app.NumberRepo")*.type == [Integer]

        and: "the definition of the type advice is put in answers for the type itself"
        keys(proxied) == ["ProxiedRepo", "Repo"] as Set
        proxied.getTypeArguments("app.Repo")*.type == [Integer]
        definitions.find { it.key.startsWith('$ProxiedUserRepo$Definition$Intercepted') }.value.getTypeArguments("app.UserRepo")*.type == [String]
    }

    void "an introspection answers the type arguments of what a data class implements, as its definition does"() {
        given:
        java('''
package beside;

public interface Container<E, F> {
}
''', '''
package beside;

public interface Flipped<F, E> extends Container<E, F> {
}
''', '''
package beside;

public interface Strings extends Iterable<String> {
}
''')
        String source = '''
import { Flipped, Strings } from "java:beside";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Iterator } from "java:java.util";
import type { JavaIterable, int } from "micronaut";

export interface Validator<A, T> {
    isValid(value: T): boolean;
    describe(value: A): string;
}

@Introspected
@Singleton
export class Bound implements Validator<string, int> {
    isValid(value: int): boolean {
        return true;
    }

    describe(value: string): string {
        return value;
    }
}

@Introspected
@Singleton
export class Open<T> implements Validator<string, T> {
    isValid(value: T): boolean {
        return true;
    }

    describe(value: string): string {
        return value;
    }
}

@Introspected
@Singleton
export class Holder<X, Y> implements Flipped<X, Y> {
}

@Introspected
export class Table<K, V> {
}

@Introspected
@Singleton
export class Swapped<K, V> extends Table<V, K> {
}

@Introspected
@Singleton
export class Nested<X> extends Table<string, X[]> {
}

@Introspected
@Singleton
export class Plain {
}
'''
        ApplicationContext context = buildContext(source)
        def introspection = { String name -> getIntrospection(context, "app." + name) }
        def definition = { String name -> getBeanDefinition(context, "app." + name) }

        expect:
        introspection("Bound").getTypeArguments("app.Validator")*.type == [String, Integer]
        introspection("Bound").getTypeArguments("app.Validator")*.name == ["A", "T"]
        introspection("Bound").getTypeArguments(Comparable) == []
        introspection("Bound").getTypeArguments("does.not.Exist") == []

        and: "an argument that is left open is the variable"
        introspection("Open").getTypeArguments("app.Validator")*.type == [String, Object]
        introspection("Open").getTypeArguments("app.Validator")[1].isTypeVariable()
        introspection("Open").getTypeArguments()*.name == ["T"]

        and: "in the variables of the class, by their position"
        variableNames(introspection("Holder").getTypeArguments("beside.Flipped")) == ["X", "Y"]
        introspection("Holder").getTypeArguments("beside.Container")*.name == ["E", "F"]
        variableNames(introspection("Holder").getTypeArguments("beside.Container")) == ["Y", "X"]
        variableNames(introspection("Swapped").getTypeArguments("app.Table")) == ["V", "K"]
        introspection("Nested").getTypeArguments("app.Table")*.type == [String, List]
        variableNames(introspection("Nested").getTypeArguments("app.Table")[1].typeParameters as List) == ["X"]

        and: "and the same as the definition"
        ["Bound": "app.Validator", "Open": "app.Validator", "Holder": "beside.Container", "Swapped": "app.Table", "Nested": "app.Table"].every { String name, String supertype ->
            introspection(name).getTypeArguments(supertype) == definition(name).getTypeArguments(supertype)
        }

        and: "nothing where nothing is bound"
        introspection("Plain").getTypeArguments() == []
        introspection("Plain").getTypeArguments("app.Validator") == []
        introspection("Plain").getTypeArguments((Class) null) == []
        introspection("Plain").getTypeArguments((String) null) == []

        cleanup:
        context.close()
    }

    void "an executable method is described with the type it returns: #returned"() {
        expect:
        buildBeanDefinition("app", "Test", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Test {
    @Executable
    test(): RETURNED {
        throw new Error();
    }
}
'''.replace("RETURNED", returned)).getRequiredMethod("test").getDescription(true).startsWith(described)

        where:
        returned                   | described
        "Map<string, int>[]"       | "List<Map<String, Integer>>"
        "string[][]"               | "List<List<String>>"
        "string[]"                 | "List<String>"
        "Record<string, int>"      | "Map<String, Integer>"
        "Map<string, Set<string>>" | "Map<String, Set<String>>"
    }

    void "the type arguments of what a factory makes, also where its method is advised"() {
        given:
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { BeanCreatedEventListener } from "java:io.micronaut.context.event";
import type { BeanCreatedEvent } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
import { Function } from "java:java.util.function";
import type { int } from "micronaut";
import { annotation } from "micronaut";

export const Mutating = annotation(Around);

@Singleton
@InterceptorBean(Mutating)
export class MutatingInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

export interface Foo extends Function.Required<string, int> {
}

export class Ten implements Foo {
    apply(value: string): int {
        return 10;
    }
}

export class Listener implements BeanCreatedEventListener.Required<Ten> {
    onCreated(event: BeanCreatedEvent<Ten>): Ten {
        return event.getBean();
    }
}

@Factory
export class Functions {
    @Bean
    plain(): Function.Required<string, int> {
        return new Ten();
    }

    @Bean
    inherited(): Foo {
        return new Ten();
    }

    @Bean
    @Mutating
    advised(): Function.Required<string, int> {
        return new Ten();
    }

    @Bean
    listener(): BeanCreatedEventListener.Required<Ten> {
        return new Listener();
    }
}
''')
        def of = { String method -> definitions.findAll { it.key.contains('$Functions$' + method) }.values() }

        expect:
        ["Plain", "Inherited", "Advised"].every { String method ->
            !of(method).isEmpty() && of(method).every { it.getTypeArguments(Function)*.type == [String, Integer] && it.getTypeArguments(Function)*.name == ["T", "R"] }
        }
        of("Listener").every { it.getTypeArguments(io.micronaut.context.event.BeanCreatedEventListener)*.type*.name == ["app.Ten"] }
    }
}
