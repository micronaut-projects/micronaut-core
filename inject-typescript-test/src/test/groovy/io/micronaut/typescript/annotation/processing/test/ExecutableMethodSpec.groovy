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
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.Introspected
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ExecutableMethod
import io.micronaut.inject.validation.RequiresValidation

/**
 * The methods of a class written in TypeScript that the framework calls without reflection.
 */
class ExecutableMethodSpec extends AbstractTypeScriptTypeElementSpec {

    private static Map<String, List<String>> signatures(BeanDefinition<?> definition) {
        return definition.executableMethods.collectEntries { [it.methodName + "/" + it.arguments.length, it.argumentTypes*.name + [it.returnType.type.name]] }
    }

    void "the methods of a class that is executable, with their types and the annotations of their parameters"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "MyBean", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Named } from "java:jakarta.inject";
import type { int } from "micronaut";

export class Parent {
    protected protectedMethod(): void {
    }

    private privateMethod(): void {
    }

    inherited(): string {
        return "inherited";
    }
}

@Executable
export class MyBean extends Parent {
    methodOne(@Named("foo") one: string): string {
        return "good";
    }

    methodTwo(one: string, two: int): int {
        return two;
    }

    methodZero(): void {
    }

    async later(): Promise<string> {
        return "later";
    }

    static methodStatic(): string {
        return "static";
    }

    #hidden(): void {
    }

    private privateOwn(): void {
        this.#hidden();
    }
}
''')

        expect: "a method the class inherits, and no protected, private or static one"
        definition.executableMethods*.methodName as Set == ["methodOne", "methodTwo", "methodZero", "later", "inherited"] as Set
        signatures(definition) == ["methodOne/1": ["java.lang.String", "java.lang.String"], "methodTwo/2": ["java.lang.String", "int", "int"], "methodZero/0": ["void"],
                                   "later/0": ["java.util.concurrent.CompletionStage"], "inherited/0": ["java.lang.String"]]
        definition.findMethod("methodOne", String).get().arguments[0].annotationMetadata.stringValue(AnnotationUtil.NAMED).get() == "foo"
        definition.findMethod("methodTwo", String, int).get().argumentNames == ["one", "two"] as String[]
    }

    void "a class with only executable methods is no bean"() {
        expect:
        buildBeanDefinition("app", "MyBean", '''
import { Executable } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

export class MyBean {
    @Executable
    round(num: number): int {
        return Math.round(num);
    }
}
''') == null

        and: "nor is an abstract one"
        buildBeanDefinition("app", "GenericController", '''
import { Executable } from "java:io.micronaut.context.annotation";

export abstract class GenericController<T> {
    abstract getPath(): string;

    @Executable
    save(entity: T): string {
        return "parent";
    }
}
''') == null
    }

    void "the arguments of a method are found by their names"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "MyBean", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class MyBean {
    @Executable
    greet(name: string, times: int, suffix: string): string {
        return name.repeat(times) + suffix;
    }

    @Executable
    run(): void {
    }
}
''')
        ExecutableMethod<?, ?> greet = definition.getRequiredMethod("greet", String, int, String)

        expect:
        ["name", "times", "suffix", "missing"].collect { greet.argumentIndexOf(it) } == [0, 1, 2, -1]
        definition.getRequiredMethod("run").argumentIndexOf("name") == -1
        greet.getArgument("times").get().is(greet.arguments[1])
        greet.getArgument("times").get().type == int
        !greet.getArgument("missing").present

        when:
        greet.argumentIndexOf(null)

        then:
        thrown(NullPointerException)
    }

    void "a method is called through the definition and a handle, whatever it takes and returns"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Repeatable } from "java:java.lang.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int, JavaIterable, long } from "micronaut";

class TimesMembers {
    declare value: (typeof Again)[];
}
export const Times = annotation(TimesMembers);

@Executable
@Repeatable(Times)
class AgainMembers {
    declare value: string;
}
export const Again = annotation(AgainMembers);

@Singleton
export class BookController {
    @Executable
    show(id: long | null): string {
        return `${id} - The Stand`;
    }

    @Executable
    showPrimitive(id: long): string {
        return `${id} - The Stand`;
    }

    @Executable
    showArray(ids: long[]): string {
        return `${ids[0]} - The Stand`;
    }

    @Executable
    showVoidReturn(names: JavaIterable<string>): void {
    }

    @Executable
    showPrimitiveReturn(values: int[]): int {
        return values[0];
    }

    @Executable
    static showStatic(id: long): string {
        return `${id} - static`;
    }

    @Again("a")
    @Again("b")
    again(): string {
        return "again";
    }

    private showPrivate(id: long): string {
        return `${id} - private`;
    }

    notExecutable(id: long): string {
        return this.showPrivate(id);
    }
}
''')
        Class<?> type = context.classLoader.loadClass("app.BookController")
        def call = { String name, List<Class<?>> types, Object... arguments -> context.findExecutionHandle(type, name, types as Class[]).get().invoke(arguments) }

        expect:
        call("show", [Long], 1L) == "1 - The Stand"
        call("showPrimitive", [long], 1L) == "1 - The Stand"
        call("showArray", [List], [1L]) == "1 - The Stand"
        call("showVoidReturn", [Iterable], ["test"]) == null
        call("showPrimitiveReturn", [List], [1]) == 1
        call("again", []) == "again"
        context.findExecutionHandle(type, "show", Long).get().returnType.type == String

        and: "a static method without an object"
        context.getBeanDefinition(type).findMethod("showStatic", long).get().with {
            it.declaringType == type && it.invoke(null, 1L) == "1 - static"
        }

        and: "no other"
        !context.findExecutionHandle(type, "showPrivate", long).present
        !context.findExecutionHandle(type, "notExecutable", long).present

        when:
        context.findExecutionHandle(type, "show", Long).get().invoke("bad")

        then:
        def e = thrown(IllegalArgumentException)
        e.message == "Invalid type [java.lang.String] for argument [Long id] of method: String show(Long id)"

        cleanup:
        context.close()
    }

    void "a static method is executable by its own annotation, and not by that of the class or as a listener"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "MyBean", '''
import { Executable } from "java:io.micronaut.context.annotation";
import type { StartupEvent } from "java:io.micronaut.context.event";
import { EventListener } from "java:io.micronaut.runtime.event.annotation";
import { Named, Singleton } from "java:jakarta.inject";

@Singleton
@Executable
export class MyBean {
    @Executable
    static methodOne(@Named("foo") one: string): string {
        return "good" + one;
    }

    static methodTwo(one: string, two: string): string {
        return "good" + one + two;
    }

    @EventListener
    static onStartup(event: StartupEvent): void {
    }
}
''')

        expect:
        definition.executableMethods*.methodName == ["methodOne"]
        definition.executableMethods[0].arguments[0].annotationMetadata.stringValue(AnnotationUtil.NAMED).get() == "foo"
    }

    void "a method that overrides an inherited one is written once, and the types of a generic superclass are those of the class"() {
        given:
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export abstract class GenericController<T> {
    abstract getPath(): string;

    @Executable
    save(entity: T): string {
        return "parent";
    }

    @Executable
    list(): string {
        return "parent";
    }
}

@Executable
@Singleton
export class StatusController extends GenericController<string> {
    getPath(): string {
        return "/statuses";
    }

    save(entity: string): string {
        return "child";
    }
}

export abstract class Crud<T, ID extends object | number> {
    @Executable
    save(entity: T): T {
        return entity;
    }

    @Executable
    find(id: ID): T | null {
        return null;
    }

    abstract create(id: ID): T;
}

@Executable
@Singleton
export class NameController extends Crud<string, int> {
    create(id: int): string {
        return String(id);
    }
}

export abstract class X {
    @Executable
    test(): void {
    }
}

export abstract class Y extends X {
    test(): void {
    }
}

@Singleton
export class Z extends Y {
    test(): void {
    }
}
''')

        expect:
        signatures(definitions['$StatusController$Definition']) == ["getPath/0": ["java.lang.String"], "save/1": ["java.lang.String", "java.lang.String"], "list/0": ["java.lang.String"]]
        signatures(definitions['$NameController$Definition']) == ["create/1": ["java.lang.Integer", "java.lang.String"], "save/1": ["java.lang.String", "java.lang.String"],
                                                                 "find/1": ["java.lang.Integer", "java.lang.String"]]
        definitions['$Z$Definition'].executableMethods.size() == 1
    }

    void "the annotations of a class are not those of a parameter, a result or a type argument that names it"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "MyBean", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Valid } from "java:jakarta.validation";
import { annotation } from "micronaut";

export const MyEntity = annotation();

@Introspected
@MyEntity
export class Book {
    title = "";
}

@Singleton
export class MyBean {
    @Executable
    saveAll(@Valid books: Book[]): void {
    }

    @Executable
    saveAny<T extends Book>(@Valid books: T[]): void {
    }

    @Executable
    save(@Valid book: Book): void {
    }

    @Executable
    get(): Book | null {
        return null;
    }
}
''')
        def method = { String name -> definition.executableMethods.find { it.methodName == name } }
        def described = { it.hasAnnotation("app.MyEntity") || it.hasStereotype(Introspected) }

        expect:
        !described(method("saveAll").arguments[0].firstTypeVariable.get().annotationMetadata)
        !described(method("saveAny").arguments[0].firstTypeVariable.get().annotationMetadata)
        !described(method("save").arguments[0].annotationMetadata)
        !described(method("get").returnType.annotationMetadata)
        method("saveAll").arguments[0].annotationMetadata.hasAnnotation("jakarta.validation.Valid")
        definition.executableMethods.every { !it.hasStereotype(RequiresValidation) }
    }

    void "a rest parameter is a list to Java, and its values are the arguments of the call"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string) {
    }
}

@Singleton
export class MyBean {
    @Executable
    join(separator: string, ...names: string[]): string {
        return names.join(separator) + " " + names.length + " " + Array.isArray(names);
    }

    @Executable
    sum(...values: int[]): int {
        return values.reduce((total, value) => total + value, 0);
    }

    @Executable
    async titles(...books: Book[]): Promise<string> {
        return books.map(book => book.title).join();
    }
}

@Singleton
export class Caller {
    constructor(private readonly bean: MyBean) {
    }

    call(): string {
        return this.bean.join("+", "a", "b");
    }
}
''')
        Class<?> type = context.classLoader.loadClass("app.MyBean")
        BeanDefinition<?> definition = context.getBeanDefinition(type)
        ExecutableMethod join = definition.executableMethods.find { it.methodName == "join" }

        expect:
        join.arguments[1].type == List
        join.arguments[1].firstTypeVariable.get().type == String
        join.invoke(context.getBean(type), "+", ["a", "b"]) == "a+b 2 true"
        definition.executableMethods.find { it.methodName == "sum" }.invoke(context.getBean(type), [1, 2]) == 3
        context.getBean(type).join("+", null) == " 0 true"
        context.getBean(type).titles([context.classLoader.loadClass("app.Book").newInstance("Dune")]).toCompletableFuture().get() == "Dune"
        getBean(context, "app.Caller").call() == "a+b 2 true"

        cleanup:
        context.close()
    }

    void "the executable methods of what a factory makes are those of its type"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Executable, Factory } from "java:io.micronaut.context.annotation";
import { Function } from "java:java.util.function";
import type { int } from "micronaut";

export class Ten implements Function.Required<string, int> {
    apply(value: string): int {
        return 10;
    }
}

@Factory
export class Functions {
    @Bean
    @Executable
    myFunc(): Function.Required<string, int> {
        return new Ten();
    }
}
''')
        def definition = context.getBeanDefinition(java.util.function.Function)

        expect:
        definition.findMethod("apply", String).present
        definition.getTypeArguments(java.util.function.Function)*.name == ["T", "R"]
        definition.getTypeArguments(java.util.function.Function)*.type == [String, Integer]
        context.getBean(java.util.function.Function).apply("x") == 10

        cleanup:
        context.close()
    }
}
