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

import io.micronaut.aop.Introduction
import io.micronaut.aop.InterceptorBinding
import io.micronaut.aop.InterceptorKind
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Mapper
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.Blocking
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.visitor.VisitorContext
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank

import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

/**
 * Classes with methods that an interceptor written in TypeScript implements, and interfaces that advice adds to a class.
 */
class IntroducedTypeSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, InterceptorBean, Introduction } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Executable, Prototype, Value } from "java:io.micronaut.context.annotation";
import { ApplicationEventListener } from "java:io.micronaut.context.event";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Blocking, Introspected } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import { Runnable } from "java:java.lang";
import { annotation, provided } from "micronaut";
import type { JavaList, JavaOptional, int } from "micronaut";

export const Stub = annotation<{ value?: string }>(Introduction);
export const Mutating = annotation(Around);

@InterceptorBean(Mutating)
@Singleton
export class MutatingInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        for (const parameter of context.getParameters().values()) {
            if (parameter.getName() === "name") {
                parameter.setValue("changed");
            }
        }
        return context.proceed();
    }
}
'''

    private static final String ECHO = IMPORTS + '''
@InterceptorBean(Stub)
@Singleton
export class StubInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        const values = context.getParameterValues();
        return values.length === 0 ? `introduced ${context.getMethodName()}` : values[0];
    }
}
'''

    private AnnotationMapper<?> mapper

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mapper != null && annotationName == ((NamedAnnotationMapper) mapper).name ? [mapper] : []
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS)
    }

    void "an abstract class that is implemented keeps its injection points, its methods and what it inherits"() {
        given:
        ApplicationContext context = buildContext(ECHO + '''
@Singleton
export class Other {
}

export class Base {
    private calls: int = 0;

    helper(): string {
        this.calls += 1;
        return `helped ${this.calls}`;
    }
}

@Stub
@Singleton
@OneObject
export abstract class AbstractBean extends Base {
    @Value("${foo.bar}")
    private foo: string = "";

    @Inject
    private other: Other | null = null;

    private methodOther: Other | null = null;
    private methodValue = "";

    @Inject
    setOther(other: Other): void {
        this.methodOther = other;
    }

    @Inject
    setValue(@Value("${foo.bar}") value: string): void {
        this.methodValue = value;
    }

    abstract isAbstract(): string;

    @Executable
    nonAbstract(): string {
        return "good";
    }

    injected(): boolean {
        return this.foo === "something" && this.other != null && this.methodOther === this.other && this.methodValue === "something";
    }

    both(): string {
        return `${this.isAbstract()} ${this.nonAbstract()}`;
    }
}
''', ["foo.bar": "something"])
        def definition = getBeanDefinition(context, "app.AbstractBean")
        def bean = getBean(context, "app.AbstractBean")
        Class<?> base = context.classLoader.loadClass("app.Base")

        expect:
        !definition.isAbstract()
        definition.injectedFields*.name.containsAll(["foo", "other"])
        definition.injectedMethods*.name.containsAll(["setOther", "setValue"])
        definition.findMethod("nonAbstract").isPresent()
        bean.nonAbstract() == "good"
        bean.isAbstract() == "introduced isAbstract"
        bean.injected()
        bean.both() == "introduced isAbstract good"

        and: "the class it extends is a supertype, with its state"
        context.getBean(base).is(bean)
        bean.helper() == "helped 1"
        bean.helper() == "helped 2"

        cleanup:
        context.close()
    }

    void "advice adds a Java interface to a class, also one that has advice around it and one that is generic"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
@Introduction({ interfaces: Runnable })
class RunnableMembers {
}
export const RunnableAdvice = annotation(RunnableMembers);

@Around
@Introduction({ interfaces: Runnable })
class BothMembers {
}
export const RunnableAround = annotation(BothMembers);

@Introduction({ interfaces: ApplicationEventListener })
class ListenerMembers {
}
export const ListenerAdvice = annotation(ListenerMembers);

@OneObject
@Singleton
@InterceptorBean([RunnableAdvice])
export class Introducing implements MethodInterceptor.Required<any, any> {
    runs: int = 0;

    intercept(context: MethodInvocationContext<any, any>): any {
        switch (context.getMethodName()) {
            case "run":
                this.runs += 1;
                return null;
            case "getBar":
                return "introduced";
            default:
                return context.proceed();
        }
    }

    count(): int {
        return this.runs;
    }
}

@Singleton
@InterceptorBean([RunnableAround])
export class IntroducingAround implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.getMethodName() === "run" ? null : context.getMethodName() === "getId" ? 1 : context.proceed();
    }
}

@Singleton
@InterceptorBean([ListenerAdvice])
export class Listening implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.getMethodName() === "onApplicationEvent" ? null : context.proceed();
    }
}

@RunnableAdvice
@Singleton
export class Concrete {
    @Executable
    getFoo(): string {
        return "good";
    }
}

@RunnableAdvice
@Singleton
export abstract class Abstract {
    getFoo(): string {
        return "good";
    }

    abstract getBar(): string;
}

@RunnableAround
@Singleton
export class Surrounded {
    @Executable
    getId(): int {
        return 99;
    }

    @Executable
    getName(): string | null {
        return null;
    }
}

@ListenerAdvice
@Singleton
export class Listener {
}
''')
        def concrete = getBean(context, "app.Concrete")
        def abstracted = getBean(context, "app.Abstract")
        def surrounded = getBean(context, "app.Surrounded")

        expect:
        [concrete, abstracted, surrounded].every { it instanceof Runnable }
        getBeanDefinition(context, "app.Concrete").executableMethods*.name.containsAll(["getFoo", "run"])
        concrete.getFoo() == "good"
        abstracted.getFoo() == "good"
        abstracted.getBar() == "introduced"

        when:
        [concrete, abstracted]*.run()

        then:
        getBean(context, "app.Introducing").count() == 2

        when:
        surrounded.run()

        then:
        surrounded.getId() == 1
        surrounded.getName() == null
        getBean(context, "app.Listener") instanceof ApplicationEventListener

        when:
        ((ApplicationEventListener) getBean(context, "app.Listener")).onApplicationEvent("event")

        then:
        noExceptionThrown()

        cleanup:
        context.close()
    }

    void "the methods that are implemented: their annotations, their arguments and the advice around them"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
@Introspected
export class Book {
    constructor(readonly title: string) {
    }
}

@InterceptorBean(Stub)
@Singleton
export class StubInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        const value = context.stringValue(Stub).orElse(null);
        if (value) {
            return Number(value);
        }
        const values = context.getParameterValues();
        return values.length === 0 ? null : values[0];
    }
}

export const Guard = annotation(Around);

@InterceptorBean(Guard)
@Singleton
export class GuardInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        throw new Error("around interceptor executed");
    }
}

@Stub
export abstract class Example {
    @Stub("10")
    number(): int {
        return provided();
    }

    @Guard
    @Stub("10")
    guarded(): int {
        return provided();
    }

    abstract nothing(): string | null;

    send(book: Book): Book {
        return provided();
    }

    @Mutating
    concrete(name: string): string {
        return name;
    }

    @Executable
    save(@NotBlank name: string, @Min(1) age: int): void {
        return provided();
    }

    @Blocking
    @Executable
    saveTwo(@Min(1) name: string): void {
        return provided();
    }
}

export abstract class Generic<T> {
    abstract generics(name: T, age: int): T;
}

@Stub
@Mutating
@Singleton
export abstract class Surrounded extends Generic<string> {
    abstract test(name: string): string;
    abstract aged(name: string, age: int): string;
}

@Singleton
export class Caller {
    constructor(private readonly example: Example, private readonly surrounded: Surrounded) {
    }

    number(): int {
        return this.example.number();
    }

    title(title: string): string {
        const book = this.example.send(new Book(title));
        return `${book instanceof Book} ${book.title}`;
    }

    nothing(): boolean {
        return this.example.nothing() === null;
    }

    generics(): string {
        return this.surrounded.generics("test", 1);
    }
}
''')
        def example = getBean(context, "app.Example")
        def caller = getBean(context, "app.Caller")
        def surrounded = getBean(context, "app.Surrounded")
        def methods = getBeanDefinition(context, "app.Example").executableMethods.collectEntries { [it.methodName, it] }

        expect:
        example.number() == 10
        caller.number() == 10
        caller.nothing()
        caller.title("The Guide") == "true The Guide"
        example.concrete("test") == "changed"
        surrounded.test("test") == "changed"
        surrounded.aged("test", 10) == "changed"
        surrounded.generics("test", 10) == "changed"
        caller.generics() == "changed"

        and:
        methods.save.returnType.type == void
        methods.save.arguments[0].annotationMetadata.hasAnnotation(NotBlank)
        methods.save.arguments[1].annotationMetadata.intValue(Min).asInt == 1
        methods.saveTwo.arguments[0].annotationMetadata.hasAnnotation(Min)
        methods.saveTwo.hasDeclaredAnnotation(Blocking)

        when: "advice around a method runs before what implements it"
        example.guarded()

        then:
        RuntimeException e = thrown()
        e.message.contains("around interceptor executed")

        cleanup:
        context.close()
    }

    void "the types of methods that come from a generic Java interface and from a generic class"() {
        given:
        java('''
package repositories;

import java.util.Optional;

public interface CrudRepository<E, ID> {
    <S extends E> S save(S entity);

    Optional<E> findById(ID id);

    Iterable<E> findAll();
}
''')
        ApplicationContext context = buildContext(IMPORTS + '''
import type { CrudRepository } from "java:repositories";

@Introspected
export class Person {
    constructor(readonly name: string) {
    }
}

@Introspected
export class SubPerson extends Person {
    constructor(name: string, readonly age: int) {
        super(name);
    }
}

@InterceptorBean(Stub)
@Singleton
export class StubInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return null;
    }
}

export interface PersonRepository extends CrudRepository<Person, int> {
}

@Stub
export abstract class PersonRepository {
    abstract savePerson(person: Person): void;
}

export abstract class People<T extends Person> {
    abstract getPerson(): T | null;
    abstract getPeople(): T[] | null;
    abstract save(person: T | null): void;
    abstract saveAll(people: T[]): void;
}

@Stub
@Singleton
@Executable
export abstract class SubPeople extends People<SubPerson> {
}
''')
        def repository = getBeanDefinition(context, "app.PersonRepository").executableMethods.collectEntries { [it.methodName, it] }
        def people = getBeanDefinition(context, "app.SubPeople").executableMethods.collectEntries { [it.methodName, it] }
        def bean = getBean(context, "app.SubPeople")

        expect:
        !getBeanDefinition(context, "app.PersonRepository").getTypeArguments("repositories.CrudRepository").isEmpty()
        repository.save.returnType.type.name == "app.Person"
        repository.save.arguments[0].type.name == "app.Person"
        repository.findById.arguments[0].type == Integer
        repository.findById.returnType.type == Optional
        repository.findById.returnType.typeVariables["T"].type.name == "app.Person"
        repository.findAll.returnType.type == Iterable
        repository.findAll.returnType.typeVariables["T"].type.name == "app.Person"
        repository.savePerson.arguments[0].type.name == "app.Person"

        and:
        people.keySet() == ["getPerson", "getPeople", "save", "saveAll"] as Set
        people.getPerson.returnType.type.name == "app.SubPerson"
        people.getPeople.returnType.type == List
        people.getPeople.returnType.asArgument().typeVariables["E"].type.name == "app.SubPerson"
        people.save.arguments[0].type.name == "app.SubPerson"
        people.saveAll.arguments[0].typeVariables["E"].type.name == "app.SubPerson"
        bean.getPerson() == null
        bean.getPeople() == null
        people.getPerson.invoke(bean) == null

        cleanup:
        context.close()
    }

    void "what an interceptor returns reaches TypeScript as the method declares it: #shape"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
import { ArrayList, LinkedHashSet, Optional } from "java:java.util";
import { CompletableFuture } from "java:java.util.concurrent";

@Introspected
export class Person {
    constructor(readonly name: string) {
    }

    greet(): string {
        return `I am ${this.name}`;
    }
}

@InterceptorBean(Stub)
@Singleton
export class StubInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        const person = new Person(context.getMethodName());
        switch (context.getMethodName()) {
            case "list":
                return [person];
            case "set": {
                return new Set([person]);
            }
            case "optional":
                return Optional.of(person);
            case "later":
                return CompletableFuture.completedFuture(person);
            case "stream":
                return (async function* () { yield person; })();
            default:
                return person;
        }
    }
}

@Stub
@Prototype
export abstract class Repository {
    abstract one(): Person;
    abstract list(): Person[];
    abstract set(): Set<Person>;
    abstract optional(): JavaOptional<Person>;
    abstract later(): Promise<Person>;
    abstract stream(): AsyncIterable<Person>;
}

@Singleton
export class Caller {
    constructor(private readonly repository: Repository) {
    }

    one(): string {
        return this.repository.one().greet();
    }

    list(): string {
        return this.repository.list().map(it => it.greet()).join();
    }

    set(): string {
        return [...this.repository.set()].map(it => it.greet()).join();
    }

    optional(): string {
        return this.repository.optional().get().greet();
    }

    async later(): Promise<string> {
        return (await this.repository.later()).greet();
    }

    async stream(): Promise<string> {
        for await (const person of this.repository.stream()) {
            return person.greet();
        }
        return "none";
    }
}
''')
        def result = getBean(context, "app.Caller")."$shape"()

        expect:
        (result instanceof CompletionStage ? await(result) : result) == "I am " + shape

        cleanup:
        context.close()

        where:
        shape << ["one", "list", "set", "optional", "later", "stream"]
    }

    void "a mapper adds an interface to a class, and a method annotation makes an abstract class a bean"() {
        given:
        java('''
package markers;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface ListenerMarker {
}
''', '''
package markers;

import io.micronaut.aop.InterceptorBinding;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import jakarta.inject.Singleton;
import java.util.ArrayList;
import java.util.List;

@Singleton
@InterceptorBinding(ListenerMarker.class)
public class ListenerInterceptor implements MethodInterceptor<Object, Object> {
    public final List<Object> received = new ArrayList<>();

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        received.add(context.getParameterValues()[0]);
        return null;
    }
}
''')
        mapper = new NamedAnnotationMapper() {
            @Override
            String getName() {
                return "markers.ListenerMarker"
            }

            @Override
            List<AnnotationValue<?>> map(AnnotationValue annotation, VisitorContext visitorContext) {
                return [
                    AnnotationValue.builder(Introduction).member("interfaces", ApplicationEventListener).build(),
                    AnnotationValue.builder(InterceptorBinding).value(visitorContext.getClassElement("markers.ListenerMarker").get().name).build()
                ] as List<AnnotationValue<?>>
            }
        }
        ApplicationContext context = buildContext('''
import { Mapper } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { ListenerMarker } from "java:markers";
import { provided } from "micronaut";

@ListenerMarker
@Singleton
export class Marked {
}

@Introspected
export class ContactForm {
    constructor(readonly firstName: string) {
    }
}

@Introspected
export class ContactEntity {
    constructor(readonly firstName: string) {
    }
}

export abstract class ContactMappers {
    @Mapper
    toEntity(form: ContactForm): ContactEntity {
        return provided();
    }
}
''')
        def marked = getBean(context, "app.Marked")
        def mappers = getBeanDefinition(context, "app.ContactMappers")

        expect:
        marked instanceof ApplicationEventListener

        when:
        ((ApplicationEventListener) marked).onApplicationEvent("event")

        then:
        context.getBean(context.classLoader.loadClass("markers.ListenerInterceptor")).received == ["event"]

        and:
        mappers.hasAnnotation(Mapper)
        mappers.getAnnotation(InterceptorBinding).classValue().get() == Mapper
        mappers.getAnnotation(InterceptorBinding).enumValue("kind", InterceptorKind).get() == InterceptorKind.INTRODUCTION

        cleanup:
        context.close()
    }

    void "the interfaces an annotation of the framework adds"() {
        expect:
        buildIntroducedBeanDefinition("app", "ChatClient", '''
import { ClientWebSocket } from "java:io.micronaut.websocket.annotation";

@ClientWebSocket("/chat/{topic}/{username}")
export abstract class ChatClient {
    abstract send(message: string): void;
}
''').executableMethods*.name.contains("setWebSocketSession")
    }

    void "an inherited abstract method keeps annotations that are repeated"() {
        given:
        def definition = buildIntroducedBeanDefinition("app", "Custom", IMPORTS + '''
import { PropertySource, Property } from "java:io.micronaut.context.annotation";

export abstract class Crud {
    @Executable
    @Property({ name: "a", value: "base" })
    save(value: string): string {
        return provided();
    }
}

@Stub
@Singleton
@Executable
export abstract class Custom extends Crud {
}
''')
        def method = definition.findMethod("save", String).get()

        expect:
        method.annotationMetadata.getAnnotationValuesByName("io.micronaut.context.annotation.Property")*.stringValue()*.get() == ["base"]
    }
}
