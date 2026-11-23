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

import io.micronaut.aop.Intercepted
import io.micronaut.aop.InterceptedProxy
import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.annotation.Executable
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.runtime.context.scope.refresh.RefreshScope
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import jakarta.validation.constraints.Size

import spock.lang.PendingFeature

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

/**
 * Executable methods of TypeScript classes, advice around their constructors, and the proxies in front of beans of a scope.
 */
class ExecutableCallSpec extends AbstractTypeScriptTypeElementSpec {

    private final Recorder recorder = new Recorder()

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.singletons(recorder)
    }

    private List<String> recorded() {
        return recorder.recorded().collect { it.substring(0, it.indexOf(" on ")) }
    }

    void "the types, the metadata and the handle of an executable method"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable, Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { Size } from "java:jakarta.validation.constraints";
import { annotation } from "micronaut";
import type { bytes, int } from "micronaut";

export const MyExecutable = annotation(Executable);

@Singleton
@Executable
export class Calculator {
    round(@Named("foo") num: number): int {
        return Math.round(num);
    }

    two(one: string, two: string): string {
        return one + two;
    }

    zero(): string {
        return "good";
    }
}

@Executable
export class Unscoped {
    one(): string {
        return "one";
    }
}

export class Book {
    constructor(readonly title: string) {
    }
}

@Singleton
export class Books {
    @Executable
    show(id: int): string {
        return `${id} - The Stand`;
    }

    @Executable
    none(title: string): Book | null {
        return null;
    }

    @Executable
    save(@Size({ max: 1024 }) data: bytes): int {
        return data.length;
    }

    @MyExecutable
    custom(data: string): string {
        return `Processed: ${data}`;
    }
}

@Singleton
export class Started {
    simple(): void {
    }

    @Executable
    abc(): void {
    }

    @Executable({ processOnStartup: true })
    foo(): void {
    }

    @Executable({ processOnStartup: true })
    bar(): void {
    }
}

@Executable
export class SuperClass {
    myBool(): boolean {
        return false;
    }

    myDouble(): number {
        return 15.5;
    }
}

@Factory
export class SuperClassFactory extends SuperClass {
}
''')
        def calculator = getBeanDefinition(context, "app.Calculator")
        Class<?> books = context.classLoader.loadClass("app.Books")
        def definition = context.getBeanDefinition(books)
        def started = getBeanDefinition(context, "app.Started")
        def factory = getBeanDefinition(context, "app.SuperClassFactory")

        expect:
        calculator.executableMethods*.methodName == ["round", "two", "zero"]
        calculator.findMethod("round", double).get().arguments[0].type == double
        calculator.findMethod("round", double).get().arguments[0].annotationMetadata.stringValue(AnnotationUtil.NAMED).get() == "foo"
        calculator.findMethod("round", double).get().returnType.type == int
        getBean(context, "app.Calculator").round(1.6d) == 2
        getBeanDefinition(context, "app.Unscoped").executableMethods*.methodName == ["one"]

        and: "an execution handle, and a method that is found by its arguments"
        context.findExecutionHandle(books, "show", int).get().invoke(1) == "1 - The Stand"
        definition.findMethod("show", int).get().returnType.type == String
        context.getBean(books).none("a title") == null
        context.getBean(books).custom("test") == "Processed: test"
        context.getBean(books).save([1, 2, 3] as byte[]) == 3
        definition.findMethod("save", byte[]).get().arguments[0].annotationMetadata.intValue(Size, "max").asInt == 1024
        definition.findMethod("show", int).get().hasAnnotation(AnnotationUtil.SINGLETON)
        definition.findMethod("show", int).get().hasDeclaredAnnotation(Executable)

        and: "methods that are processed as the application starts"
        started.executableMethods*.methodName == ["abc", "foo", "bar"]
        started.requiresMethodProcessing()
        started.executableMethodsForProcessing*.methodName == ["foo", "bar"]

        and: "methods a factory inherits"
        factory.findMethod("myBool").get().invoke(context.getBean(factory.beanType)) == false
        factory.findMethod("myDouble").get().invoke(context.getBean(factory.beanType)) == 15.5d

        cleanup:
        context.close()
    }

    void "an executable method alone makes no bean, and neither does an abstract class with one"() {
        expect:
        buildBeanDefinition("app", "Utility", '''
import { Executable } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

export class Utility {
    @Executable
    round(num: number): int {
        return Math.round(num);
    }
}
''') == null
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

    void "values of the JDK are passed to a method and returned by it as they are"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Duration, LocalDate, LocalDateTime, LocalTime, ZoneOffset } from "java:java.time";
import type { UUID } from "java:java.util";
import type { BigDecimal } from "java:java.math";

@Singleton
@Executable
export class Values {
    date(value: LocalDate): LocalDate {
        return value.getYear() === 2026 ? value : value.plusYears(1);
    }

    time(value: LocalTime): LocalTime {
        return value;
    }

    dateTime(value: LocalDateTime): LocalDateTime {
        return value;
    }

    duration(value: Duration): Duration {
        return value;
    }

    offset(value: ZoneOffset): ZoneOffset {
        return value;
    }

    uuid(value: UUID): UUID {
        return value.toString().length === 36 ? value : null!;
    }

    decimal(value: BigDecimal): BigDecimal {
        return value;
    }
}
''')
        def values = getBean(context, "app.Values")
        def definition = getBeanDefinition(context, "app.Values")
        def passed = [date: LocalDate.of(2026, 7, 21), time: LocalTime.of(12, 34, 56, 123000000), dateTime: LocalDateTime.of(2026, 7, 21, 12, 34, 56, 123000000),
            duration: Duration.ofSeconds(-1, 999999000), offset: ZoneOffset.ofHoursMinutes(5, 30),
            uuid: UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), decimal: new BigDecimal("12.3400")]

        expect:
        passed.every { name, value -> values."$name"(value) == value }
        definition.findMethod("date", LocalDate).get().returnType.type == LocalDate
        definition.findMethod("uuid", UUID).get().arguments[0].type == UUID

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "TypeScript is given the Java BigInteger, which is a number to it and no bigint: arithmetic with a bigint fails")
    void "a BigInteger is a bigint to a method that declares one"() {
        given:
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Big {
    next(value: bigint): bigint {
        return value + 1n;
    }
}
''')

        expect:
        getBean(context, "app.Big").next(new BigInteger("9007199254740993")) == new BigInteger("9007199254740994")

        cleanup:
        context.close()
    }

    void "advice around a constructor, with and without advice around the methods, and around the method of a factory"() {
        given:
        ApplicationContext context = buildContext('''
import { Around, AroundConstruct, InterceptorBean } from "java:io.micronaut.aop";
import type { ConstructorInterceptor, ConstructorInvocationContext, MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import type { Environment } from "java:io.micronaut.context.env";
import { Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";

export const Constructed = annotation(AroundConstruct);
export const Both = annotation(Around, AroundConstruct);

@Singleton
@InterceptorBean(Constructed)
export class OfConstructed implements ConstructorInterceptor.Required<any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: ConstructorInvocationContext<any>): any {
        this.recorder.record(`constructed ${context.getParameterValues().length}`);
        return context.proceed();
    }
}

@Singleton
@InterceptorBean(Constructed)
export class MethodsOfConstructed implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return "intercepted";
    }
}

@Singleton
@InterceptorBean(Both)
export class ConstructorsOfBoth implements ConstructorInterceptor.Required<any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: ConstructorInvocationContext<any>): any {
        this.recorder.record(`both ${context.getParameterValues().length}`);
        return context.proceed();
    }
}

@Singleton
@InterceptorBean(Both)
export class MethodsOfBoth implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return `${context.proceed()} intercepted`;
    }
}

@Constructed
@Singleton
export class OnlyConstructed {
    constructor(private readonly environment: Environment) {
    }

    test(): string {
        return this.environment ? "good" : "bad";
    }
}

@Both
@Singleton
export class BothAdvised {
    constructor(private readonly environment: Environment) {
    }

    test(): string {
        return this.environment ? "good" : "bad";
    }
}

export class Other {
    test(): string {
        return "other";
    }
}

@Factory
export class Others {
    @Constructed
    @Bean
    other(environment: Environment): Other {
        return new Other();
    }
}
''')

        when:
        def only = getBean(context, "app.OnlyConstructed")

        then:
        recorded() == ["constructed 1"]
        !(only instanceof Intercepted)
        only.test() == "good"

        when:
        def both = getBean(context, "app.BothAdvised")

        then:
        recorded() == ["constructed 1", "both 1"]
        both.test() == "good intercepted"
        recorded() == ["constructed 1", "both 1"]

        when:
        def other = getBean(context, "app.Other")

        then:
        other.test() == "other"
        recorded() == ["constructed 1", "both 1", "constructed 1"]

        cleanup:
        context.close()
    }

    void "the proxy in front of a refreshable bean creates it when it is called, for Java and for a class that is given it"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Refreshable } from "java:io.micronaut.runtime.context.scope";
import { PostConstruct } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Refreshable
export class Metadata {
    constructor(private readonly recorder: Recorder) {
    }

    @PostConstruct
    created(): void {
        this.recorder.record("metadata");
    }

    value(): string {
        return "good";
    }
}

export class MathService {
    result: int = 0;

    compute(num: int): int {
        return this.result + num;
    }
}

@Factory
export class MathServices {
    constructor(private readonly recorder: Recorder) {
    }

    @Bean
    @Refreshable
    math(): MathService {
        this.recorder.record("math");
        const service = new MathService();
        service.result = 42;
        return service;
    }
}

@Singleton
export class Consumer {
    constructor(private readonly metadata: Metadata, private readonly math: MathService) {
    }

    value(): string {
        return this.metadata.value();
    }

    compute(num: int): int {
        return this.math.compute(num);
    }

    service(): MathService {
        return this.math;
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        def proxy = getBean(context, "app.MathService")

        expect: "nothing is created with the proxy, nor with the class that is given it"
        proxy instanceof InterceptedProxy
        getBean(context, "app.Metadata") instanceof InterceptedProxy
        getBean(context, "app.Consumer") != null
        recorded().findAll { it in ["metadata", "math"] } == []

        when:
        def consumer = getBean(context, "app.Consumer")

        then: "the class hands back the proxy it was given"
        consumer.service() instanceof InterceptedProxy
        consumer.service().is(consumer.service())
        recorded().findAll { it in ["metadata", "math"] } == []

        when:
        def computed = [consumer.compute(1), proxy.compute(2)]

        then:
        computed == [43, 44]
        consumer.value() == "good"
        ((InterceptedProxy) proxy).interceptedTarget().is(((InterceptedProxy) proxy).interceptedTarget())

        when:
        int before = recorded().count("math")
        context.getBean(RefreshScope).refresh()

        then: "and follows the bean after a refresh"
        consumer.compute(3) == 45
        recorded().count("math") > before

        cleanup:
        context.close()
    }

    void "what a field of a refreshable factory makes is read from the factory behind the proxy"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory, Prototype } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Refreshable } from "java:io.micronaut.runtime.context.scope";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export class Reading {
    constructor(private readonly source: string) {
    }

    getSource(): string {
        return this.source;
    }
}

@Factory
@Refreshable
export class Readings {
    @Bean
    @Prototype
    reading: Reading;

    constructor(recorder: Recorder) {
        this.reading = new Reading(`instance ${recorder.next()}`);
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)

        when:
        def first = getBean(context, "app.Reading").getSource()
        def again = getBean(context, "app.Reading").getSource()
        context.getBean(RefreshScope).refresh()
        def second = getBean(context, "app.Reading").getSource()

        then:
        first == again
        second != first

        cleanup:
        context.close()
    }
}
