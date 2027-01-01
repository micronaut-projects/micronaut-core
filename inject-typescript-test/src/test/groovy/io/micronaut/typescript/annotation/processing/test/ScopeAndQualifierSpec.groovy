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
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Value
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.context.event.StartupEvent
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Consumes
import io.micronaut.http.annotation.Error
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.context.scope.ThreadLocal
import io.micronaut.runtime.http.scope.RequestScope
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.validation.Validated
import jakarta.validation.constraints.PastOrPresent
import spock.util.concurrent.PollingConditions

import java.time.LocalDate

/**
 * Scopes, qualifiers and the annotations of routes and constraints, as the definition of a bean has them, and what
 * they do.
 */
class ScopeAndQualifierSpec extends AbstractTypeScriptTypeElementSpec {

    void "a bean of the thread local scope is one for each thread: #kind"() {
        given:
        ApplicationContext context = buildContext('''
import { Factory } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { ThreadLocal } from "java:io.micronaut.runtime.context.scope";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

export const MyScope = annotation(ThreadLocal);

export interface Counter {
    setNum(num: int): void;
    total(): int;
}

@ThreadLocal
@OneObject
export class Plain implements Counter {
    private num = 0;

    setNum(num: int): void {
        this.num = num;
    }

    total(): int {
        return this.num;
    }
}

@MyScope
@OneObject
export class WithStereotype implements Counter {
    private num = 0;

    setNum(num: int): void {
        this.num = num;
    }

    total(): int {
        return this.num;
    }
}
''', [:], true)
        def bean = getBean(context, kind)

        when:
        bean.setNum(2)
        List<Integer> other = []
        Thread.start {
            other << bean.total()
            bean.setNum(4)
            other << bean.total()
        }.join()

        then:
        context.getBeanDefinition(context.classLoader.loadClass(kind)).getAnnotationNameByStereotype(AnnotationUtil.SCOPE).get() == ThreadLocal.name
        other == [0, 4]
        bean.total() == 2

        cleanup:
        context?.close()

        where:
        kind << ["app.Plain", "app.WithStereotype"]
    }

    void "a thread local bean of a factory, and one that is asked for by its interface"() {
        given:
        ApplicationContext context = buildContext('''
import { Factory } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { ThreadLocal } from "java:io.micronaut.runtime.context.scope";
import type { int } from "micronaut";

export interface Counter {
    setNum(num: int): void;
    total(): int;
}

@ThreadLocal
@OneObject
export class Plain implements Counter {
    private num = 0;

    setNum(num: int): void {
        this.num = num;
    }

    total(): int {
        return this.num;
    }
}

export interface Made {
    identity(): string;
}

let created = 0;

export class MadeCounter implements Made {
    private readonly number = ++created;

    identity(): string {
        return `${this.number}`;
    }
}

@Factory
export class Makers {
    @ThreadLocal
    made(): Made {
        return new MadeCounter();
    }
}
''', [:], true)
        def counter = getBean(context, "app.Counter")
        def made = getBean(context, "app.Made")
        def loop = eventLoops(context).loops().get(0)

        when:
        counter.setNum(2)
        List<Integer> other = []
        Thread.start {
            other << counter.total()
        }.join()
        // the module is loaded once for each loop, so the objects one loop makes are told apart by their numbers
        String first = loop.submit { made.identity() }.get()
        String again = loop.submit { made.identity() }.get()

        then:
        other == [0]
        counter.total() == 2
        first == again

        and:
        context.getBeanDefinition(context.classLoader.loadClass("app.Made")).getAnnotationNameByStereotype(AnnotationUtil.SCOPE).get() == ThreadLocal.name

        cleanup:
        context?.close()
    }

    void "a thread local bean with a life cycle is stopped as the context closes"() {
        given:
        java('''
package beside;

import jakarta.inject.Singleton;
import java.util.concurrent.atomic.AtomicInteger;

@Singleton
public class CleanupListener {
    public final AtomicInteger cleaned = new AtomicInteger();

    public void cleaned() {
        cleaned.incrementAndGet();
    }
}
''')
        ApplicationContext context = buildContext('''
import { CleanupListener } from "java:beside";
import { ThreadLocal } from "java:io.micronaut.runtime.context.scope";
import { PreDestroy } from "java:jakarta.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";

@ThreadLocal({ lifecycle: true })
@OneObject
export class LifecycleBean {
    constructor(private readonly listener: CleanupListener) {
    }

    someMethod(): void {
    }

    @PreDestroy
    stopped(): void {
        this.listener.cleaned();
    }
}
''', [:], true)
        def listener = getBean(context, "beside.CleanupListener")
        def bean = getBean(context, "app.LifecycleBean")
        2.times { Thread.start { bean.someMethod() }.join() }

        when:
        context.close()

        then:
        new PollingConditions(timeout: 5).eventually { assert listener.cleaned.get() == 2 }
    }

    void "a bean of the request scope is one for each request"() {
        given:
        ApplicationContext context = buildContext('''
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { RequestScope } from "java:io.micronaut.runtime.http.scope";
import type { int } from "micronaut";

@RequestScope
export class RequestBean {
    private num = 0;

    count(): int {
        return ++this.num;
    }
}

@Controller("/count")
export class CountController {
    constructor(private readonly bean: RequestBean) {
    }

    @Get({ produces: "text/plain" })
    count(): string {
        return `${this.bean.count()} ${this.bean.count()}`;
    }
}
''', ["micronaut.server.port": -1], true)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        def client = context.createBean(HttpClient, server.URL).toBlocking()

        expect:
        getBeanDefinition(context, "app.RequestBean").getAnnotationNameByStereotype(AnnotationUtil.SCOPE).get() == RequestScope.name
        client.retrieve("/count") == "1 2"
        client.retrieve("/count") == "1 2"

        cleanup:
        context?.close()
    }

    void "two qualifiers on one injection point, one of them with a constant of an enum"() {
        given:
        ApplicationContext context = buildContext('''
import { Inject, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export enum PaymentMethod {
    Transfer = "transfer",
    CreditCard = "credit-card"
}

export const Synchronous = annotation(Qualifier);
export const Asynchronous = annotation(Qualifier);
export const PayBy = annotation<{ value: PaymentMethod }>(Qualifier);

export interface Processor {
    describe(): string;
}

@PayBy(PaymentMethod.CreditCard)
@Synchronous
@Singleton
export class CreditCardProcessor implements Processor {
    describe(): string {
        return "card";
    }
}

@PayBy(PaymentMethod.Transfer)
@Synchronous
@Singleton
export class BankTransferProcessor implements Processor {
    describe(): string {
        return "transfer";
    }
}

@PayBy(PaymentMethod.CreditCard)
@Asynchronous
@Singleton
export class AsyncCreditCardProcessor implements Processor {
    describe(): string {
        return "async card";
    }
}

@PayBy(PaymentMethod.Transfer)
@Asynchronous
@Singleton
export class AsyncBankTransferProcessor implements Processor {
    describe(): string {
        return "async transfer";
    }
}

@Singleton
export class MyBean {
    @PayBy(PaymentMethod.CreditCard)
    @Asynchronous
    asyncCard!: Processor;

    @Inject
    @PayBy(PaymentMethod.CreditCard)
    @Synchronous
    private card!: Processor;

    @Inject
    @PayBy(PaymentMethod.Transfer)
    @Asynchronous
    protected asyncTransfer!: Processor;

    @Inject
    @PayBy(PaymentMethod.Transfer)
    @Synchronous
    private transfer!: Processor;

    constructor(@PayBy(PaymentMethod.CreditCard) @Asynchronous private readonly first: Processor, @PayBy(PaymentMethod.Transfer) @Synchronous private readonly second: Processor) {
    }

    all(): string[] {
        return [this.asyncCard, this.card, this.asyncTransfer, this.transfer, this.first, this.second].map(processor => processor.describe());
    }
}
''')

        expect:
        getBeanDefinition(context, "app.MyBean").injectedFields.size() == 4
        getBean(context, "app.MyBean").all() == ["async card", "card", "async transfer", "transfer", "async card", "transfer"]

        cleanup:
        context?.close()
    }

    void "a class and what a factory makes are named by a constant, and an injection point has its value"() {
        given:
        ApplicationContext context = buildContext('''
import { Factory, Value } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Named(Test.NAME)
@Singleton
export class Test {
    static readonly NAME = "testing123";

    @Value("${foo.bar}")
    port!: int;
}

export class Made {
}

@Factory
export class Makers {
    static readonly NAME = "made123";

    @Singleton
    @Named(Makers.NAME)
    bean(): Made {
        return new Made();
    }
}
''', ["foo.bar": 8080])
        def definition = getBeanDefinition(context, "app.Test")

        expect:
        definition.stringValue(AnnotationUtil.NAMED).get() == "testing123"
        getBeanDefinition(context, "app.Made").stringValue(AnnotationUtil.NAMED).get() == "made123"
        definition.injectedFields[0].annotationMetadata.stringValue(Value).get() == "8080"
        getBean(context, "app.Test").port == 8080

        and: "without a context, the value as it is written"
        buildBeanDefinition("app", "A", '''
import { Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class A {
    @Value("${foo.bar}")
    port!: int;
}
''').injectedFields[0].annotationMetadata.stringValue(Value).get() == '${foo.bar}'

        cleanup:
        context?.close()
    }

    void "the definition of what a factory makes has the type arguments of the class that is made"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory, Replaces } from "java:io.micronaut.context.annotation";
import type { ApplicationEventListener, StartupEvent } from "java:io.micronaut.context.event";
import { Refreshable } from "java:io.micronaut.runtime.context.scope";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class MyListener implements ApplicationEventListener.Required<StartupEvent> {
    onApplicationEvent(event: StartupEvent): void {
    }
}

@Factory
export class Test {
    @Bean
    @Replaces(MyListener)
    @Refreshable
    myListener(): MyListener {
        return new MyListener();
    }
}
''')
        def definition = context.getBeanDefinition(context.classLoader.loadClass("app.MyListener"))

        expect:
        definition.getTypeParameters(ApplicationEventListener) as List == [StartupEvent]
        definition.getTypeArguments(ApplicationEventListener)*.type == [StartupEvent]

        cleanup:
        context?.close()
    }

    void "advice with a member that is a class around a method whose parameter has annotations of the configuration and of a client"() {
        given:
        ApplicationContext context = buildContext('''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Executable, Property } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Client } from "java:io.micronaut.http.client.annotation";
import { String as JavaString } from "java:java.lang";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { JavaClassOf } from "micronaut";

export const TestAnn = annotation<{ value: JavaClassOf }>(Executable, Around);

@InterceptorBean(TestAnn)
@OneObject
export class TestInterceptor implements MethodInterceptor.Required<any, any> {
    private invoked = "";

    intercept(context: MethodInvocationContext<any, any>): any {
        this.invoked = context.classValue(TestAnn).get().getName();
        return context.proceed();
    }

    isInvoked(): string {
        return this.invoked;
    }
}

@Singleton
export class MyBean {
    @TestAnn(JavaString)
    test(@Property({ name: "foo" }) @Client("foo") foo: string): string {
        return foo;
    }
}
''')
        def bean = getBean(context, "app.MyBean")

        expect:
        bean instanceof Intercepted
        bean.test("dummy") == "dummy"
        getBean(context, "app.TestInterceptor").isInvoked() == "java.lang.String"

        cleanup:
        context?.close()
    }

    void "the annotations of a controller and of an error handler are those of their methods"() {
        given:
        def definition = buildBeanDefinition("app", "FormController", '''
import { HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { Controller, Error as ErrorHandler, Post } from "java:io.micronaut.http.annotation";

@Controller({ consumes: MediaType.APPLICATION_FORM_URLENCODED })
export class FormController {
    @Post
    simple(name: string, age: number | null): string {
        return `name: ${name}, age: ${age}`;
    }

    @ErrorHandler({ status: HttpStatus.BAD_REQUEST })
    badHandler(): HttpResponse<any> {
        return HttpResponse.status(HttpStatus.BAD_REQUEST, "You sent me bad stuff");
    }
}
''')
        def simple = definition.executableMethods.find { it.name == "simple" }
        def handler = definition.executableMethods.find { it.name == "badHandler" }

        expect:
        simple.hasStereotype(Consumes)
        simple.getValue(Consumes, MediaType[]).get() as List == [MediaType.APPLICATION_FORM_URLENCODED_TYPE]
        handler.hasStereotype(Error)
        !handler.isPresent(Error, "exception")
        !handler.isPresent(Error, "value")
        handler.isPresent(Error, "status")
        handler.getValue(Error, "status", HttpStatus).get() == HttpStatus.BAD_REQUEST
    }

    void "constraints make a bean and a declarative client validated"() {
        given:
        String source = '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { Constraint, Valid } from "java:jakarta.validation";
import { NotBlank, PastOrPresent } from "java:jakarta.validation.constraints";
import type { LocalDate } from "java:java.time";
import { Singleton } from "java:jakarta.inject";
import { annotation, provided } from "micronaut";

@Constraint({ validatedBy: [] })
class ValidURLsMembers {
    message?: string = "invalid url";
}
export const ValidURLs = annotation(ValidURLsMembers);

@Introspected
export class Links {
    @ValidURLs
    webs: string[] = [];
}

@Singleton
export class Test {
    @Executable
    setName(@NotBlank name: string): void {
    }

    @Executable
    setName2(@Valid name: string): void {
    }
}

@Client("https://exchangeratesapi.io")
export abstract class ExchangeRates {
    @Get("/{date}")
    rate(@PastOrPresent date: LocalDate): Promise<string> {
        return provided();
    }
}
'''
        def definition = buildInterceptedBeanDefinition("app", "Test", source)
        def client = buildIntroducedBeanDefinition("app", "ExchangeRates", source)
        def links = buildBeanIntrospection("app", "Links", source)

        expect:
        definition.findMethod("setName", String).get().hasStereotype(Validated)
        definition.findMethod("setName2", String).get().getAnnotationNamesByStereotype("io.micronaut.aop.Around").contains(Validated.name)
        client.findMethod("rate", LocalDate).get().hasStereotype(Validated)
        client.findMethod("rate", LocalDate).get().arguments[0].annotationMetadata.hasAnnotation(PastOrPresent)
        links.getRequiredProperty("webs", List).annotationMetadata.getDefaultValue("app.ValidURLs", "message", String).get() == "invalid url"
    }
}
