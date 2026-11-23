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
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.exceptions.NonUniqueBeanException
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import spock.lang.PendingFeature

/**
 * Beans written in TypeScript that replace other beans, of TypeScript and of Java.
 */
class ReplacesSpec extends AbstractTypeScriptTypeElementSpec {

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    // a class with the method name(), which says which class it is
    private static String named(String declaration, String name, String... decorators) {
        return (decorators + ["export class " + declaration + " {", "    name(): string {", '        return "' + name + '";', "    }", "}", "", ""]).join("\n")
    }

    private static List<String> names(Collection<?> beans) {
        return beans.collect { it.name() }.sort()
    }

    private static final String IMPORTS = '''
import { Factory, NonBinding, Primary, Replaces, Requires } from "java:io.micronaut.context.annotation";
import { Around, InterceptorBean, Introduction } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Inject, Named, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation, provided } from "micronaut";
import type { int } from "micronaut";

'''

    void "a bean that replaces another is the only one that is injected"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export interface A {
    name(): string;
}

''' + named("A1 implements A", "A1", "@Singleton") + named("A2 implements A", "A2", "@Singleton", "@Replaces(A1)") + '''
@Singleton
export class B {
    @Inject a!: A;

    constructor(private readonly all: A[]) {
    }

    names(): string {
        return this.all.map(each => each.name()).join(" ") + " " + (this.a instanceof A2);
    }
}
''')

        expect:
        getBean(context, "app.B").names() == "A2 true"
        getBean(context, "app.B").a.name() == "A2"

        cleanup:
        context.close()
    }

    void "a bean of a name or a qualifier is replaced, and the name finds the replacement"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export const One = annotation(Qualifier);
export const Two = annotation(Qualifier);
export const Three = annotation(Qualifier);

export interface E {
    name(): string;
}

export interface G {
    name(): string;
}

''' + named("E1 implements E", "E1", "@Singleton", '@Named("E1")')
            + named("E1Replacement implements E", "E1Replacement", "@Singleton", '@Replaces({ bean: E, named: "E1" })')
            + named("E2 implements E", "E2", "@Singleton", '@Named("E2")')
            + named("E2Replacement implements E", "E2Replacement", "@Singleton", '@Replaces({ value: E, named: "E2" })')
            + named("E3 implements E", "E3", "@Singleton", '@Named("E3")')
            + named("G1 implements G", "G1", "@Singleton", "@One")
            + named("G1Replacement implements G", "G1Replacement", "@Singleton", "@Replaces({ value: G, qualifier: One })", "@One")
            + named("G2 implements G", "G2", "@Singleton", "@Two")
            + named("G2Replacement implements G", "G2Replacement", "@Singleton", "@Replaces({ value: G, qualifier: Two })", "@Two")
            + named("G3 implements G", "G3", "@Singleton", "@Three"))
        def loader = context.classLoader
        def e = loader.loadClass("app.E")

        expect: "the beans of the other names and qualifiers are left"
        names(context.getBeansOfType(e)) == ["E1Replacement", "E2Replacement", "E3"]
        names(context.getBeansOfType(loader.loadClass("app.G"))) == ["G1Replacement", "G2Replacement", "G3"]

        and:
        context.getBean(e, Qualifiers.byName("E1")).name() == "E1Replacement"
        context.getBean(e, Qualifiers.byName("E2")).name() == "E2Replacement"

        cleanup:
        context.close()
    }

    void "advised and introduced beans are replaced, and replace"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export const Mutating = annotation(Around);
export const Stub = annotation(Introduction);

@Singleton
@InterceptorBean(Mutating)
export class MutatingInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return `changed ${context.proceed()}`;
    }
}

@Singleton
@InterceptorBean(Stub)
export class StubInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return "stub";
    }
}

export interface AroundOps {
    name(): string;
}

export interface Operations {
    name(): string;
}

@Singleton
@Stub
export abstract class IntroductionA implements Operations {
    name(): string {
        return provided();
    }
}

@Singleton
@Stub
export abstract class IntroductionB {
    name(): string {
        return provided();
    }
}

export interface F {
    name(): string;
}

export class Original implements F {
    name(): string {
        return "original";
    }
}

export class Other implements F {
    name(): string {
        return "replaces";
    }
}

@Factory
export class FFactory {
    @Singleton
    f(): F {
        return new Original();
    }
}

@Factory
export class FReplacesSelf {
    @Mutating
    @Singleton
    @Replaces(F)
    f(): F {
        return new Other();
    }
}

@Singleton
export class Holder {
    constructor(private readonly around: AroundOps, private readonly b: IntroductionB, private readonly f: F) {
    }

    names(): string {
        return `${this.around.name()}, ${this.b.name()}, ${this.f.name()}`;
    }
}

''' + named("AroundA implements AroundOps", "AroundA", "@Singleton", "@Mutating")
            + named("AroundReplacement implements AroundOps", "AroundReplacement", "@Singleton", "@Replaces(AroundA)")
            + named("IntroductionReplacement implements Operations", "IntroductionReplacement", "@Singleton", "@Replaces(IntroductionA)")
            + named("AnotherReplacement extends IntroductionB", "AnotherReplacement", "@Singleton", "@Replaces(IntroductionB)"))
        def type = { String name -> context.classLoader.loadClass("app." + name) }

        expect:
        names(context.getBeansOfType(type("AroundOps"))) == ["AroundReplacement"]
        names(context.getBeansOfType(type("Operations"))) == ["IntroductionReplacement"]
        names(context.getBeansOfType(type("IntroductionB"))) == ["AnotherReplacement"]

        and: "a bean of a factory with advice replaces one of the same type"
        names(context.getBeansOfType(type("F"))) == ["changed replaces"]

        and:
        getBean(context, "app.Holder").names() == "AroundReplacement, AnotherReplacement, changed replaces"

        cleanup:
        context.close()
    }

    void "a factory, a method of one and a chain of methods are replaced"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export interface C {
    name(): string;
}

export interface D {
    name(): string;
}

export interface Kept {
    name(): string;
}

''' + named("Thing implements C, D, Kept", "thing").replace("    name()", "    constructor(private readonly called: string) {\n    }\n\n    name()").replace('"thing"', "this.called") + '''
@Factory
export class CFactory {
    @Singleton
    c(): C {
        return new Thing("C1");
    }
}

@Factory
@Replaces({ factory: CFactory })
export class CFactoryReplacement {
    @Singleton
    c(): C {
        return new Thing("C2");
    }
}

@Factory
export class DFactory {
    @Singleton
    d(): D {
        return new Thing("D1");
    }

    @Singleton
    kept(): Kept {
        return new Thing("kept");
    }
}

@Factory
export class DReplacement {
    @Singleton
    @Replaces({ value: D, factory: DFactory })
    d(): D {
        return new Thing("D2");
    }
}

@Factory
@Requires({ property: "chain" })
export class DSecondReplacement {
    @Singleton
    @Replaces({ value: D, factory: DReplacement })
    d(): D {
        return new Thing("D3");
    }
}
''', chain ? ["chain": true] : [:])
        def found = { String name -> names(context.getBeansOfType(context.classLoader.loadClass("app." + name))) }

        expect:
        found("C") == ["C2"]
        found("D") == [chain ? "D3" : "D2"]
        found("Kept") == ["kept"]

        cleanup:
        context.close()

        where:
        chain << [false, true]
    }

    void "a Java bean is replaced by its type, by a type it implements and by a name"() {
        given:
        java('''
package beside;

public interface EmailSender<M, R> {
    R send();
}
''', '''
package beside;

public interface TransactionalEmailSender<M, R> {
    R send();
}
''', '''
package beside;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

@Singleton
@Named("javaxmail")
public final class DefaultEmailSender implements EmailSender<Object, String>, TransactionalEmailSender<Object, String> {
    @Override
    public String send() {
        return "default";
    }
}
''')
        ApplicationContext context = buildContext('''
import { DefaultEmailSender, EmailSender, TransactionalEmailSender } from "java:beside";
import { Replaces } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";

@Singleton
DECORATORS
export class Replacement IMPLEMENTS {
    send(): string {
        return "replacement";
    }
}

@Singleton
export class EmailController {
    constructor(private readonly sender: EmailSender<unknown, string> | null) {
    }

    send(): string {
        return this.sender === null ? "none" : this.sender.send();
    }
}
'''.replace("DECORATORS", decorators).replace("IMPLEMENTS", implementing))
        def loader = context.classLoader

        expect:
        context.getBeansOfType(loader.loadClass("beside.EmailSender"))*.class*.simpleName == [found]
        getBean(context, "app.EmailController").send() == sent
        getBean(context, "app.Replacement").send() == "replacement"

        cleanup:
        context.close()

        where:
        decorators                                                                  | implementing                                                                         | found                | sent
        '@Named("javaxmail") @Replaces({ value: EmailSender, named: "javaxmail" })' | "implements EmailSender<unknown, string>, TransactionalEmailSender<unknown, string>" | "Replacement"        | "replacement"
        '@Replaces(TransactionalEmailSender)'                                       | "implements EmailSender<unknown, string>, TransactionalEmailSender<unknown, string>" | "Replacement"        | "replacement"
        // a bean that is not of its type is no candidate where it is looked up, as in Java
        '@Replaces(DefaultEmailSender)'                                             | ""                                                                                   | "DefaultEmailSender" | "default"
    }

    @PendingFeature(reason = "Every bean written in TypeScript is a JsBeanHolder, and a replacement by name takes a type in common for a relation")
    void "a bean of the name that is of another type than the one a replacement names is not replaced"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export interface E {
    name(): string;
}

''' + named("E1 implements E", "E1", "@Singleton", '@Named("E1")')
            + named("E1Replacement implements E", "E1Replacement", "@Singleton", '@Replaces({ bean: E, named: "E1" })')
            + named("Wheel", "Wheel", "@Singleton", '@Named("E1")'))
        def types = { context.getBeanDefinitions(*it)*.beanType*.simpleName }

        expect:
        types([Object]).contains("Wheel")
        !types([Object]).contains("E1")
        types([Qualifiers.byName("E1")]).contains("Wheel")
        !types([Qualifiers.byName("E1")]).contains("E1")

        cleanup:
        context.close()
    }

    private static final String GREETER = IMPORTS + '''
export interface Greeter {
    name(): string;
}

''' + named("DefaultGreeter implements Greeter", "DefaultGreeter", "@Singleton") + named("ReplacingGreeter implements Greeter", "ReplacingGreeter", "@Singleton", "@Replaces(Greeter)")

    void "a bean that replaces the bean that replaces the interface: #left"() {
        given:
        ApplicationContext context = buildContext(GREETER + more)

        expect:
        names(context.getBeansOfType(context.classLoader.loadClass("app.Greeter"))) == left

        cleanup:
        context.close()

        where:
        more                                                                                                                                                                                              | left
        named("MockGreeter implements Greeter", "MockGreeter", "@Singleton", "@Replaces(ReplacingGreeter)")                                                                                                | ["MockGreeter"]
        // made by a factory
        named("Made implements Greeter", "Made") + "@Factory\nexport class MockFactory {\n    @Singleton\n    @Replaces(ReplacingGreeter)\n    mock(): Greeter {\n        return new Made();\n    }\n}\n"   | ["Made"]
        // replaced by a bean outside of its cycle
        named("MockGreeter implements Greeter", "MockGreeter", "@Singleton", "@Replaces(ReplacingGreeter)") + named("FinalGreeter extends MockGreeter", "FinalGreeter", "@Singleton", "@Replaces(MockGreeter)") | ["FinalGreeter"]
    }

    void "of beans that replace the same interface the primary one is taken, and none is without a preference"() {
        given:
        ApplicationContext context = buildContext(GREETER + named("MockGreeter implements Greeter", "MockGreeter", "@Singleton", "@Replaces(Greeter)", decorator))
        def greeter = context.classLoader.loadClass("app.Greeter")
        String found
        try {
            found = context.getBean(greeter).name()
        } catch (NonUniqueBeanException ignored) {
            found = "not unique"
        }

        expect:
        found == expected
        names(context.getBeansOfType(greeter)) == ["MockGreeter", "ReplacingGreeter"]

        cleanup:
        context.close()

        where:
        decorator  | expected
        "@Primary" | "MockGreeter"
        ""         | "not unique"
    }

    void "beans that replace each other in a circle all remain"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export interface Thing {
    name(): string;
}

''' + named("A implements Thing", "A", "@Singleton", "@Replaces(B)") + named("B implements Thing", "B", "@Singleton", "@Replaces(C)") + named("C implements Thing", "C", "@Singleton", "@Replaces(A)"))

        expect:
        names(context.getBeansOfType(context.classLoader.loadClass("app.Thing"))) == ["A", "B", "C"]

        cleanup:
        context.close()
    }

    private static final String HANDLER = IMPORTS + '''
@Qualifier
class HandlerMembers {
    declare value: string;
    priority?: int = 1;
    @NonBinding note?: string;
}
export const Handler = annotation(HandlerMembers);

export const Marker = annotation(Qualifier);

export interface AnyHandler {
    name(): string;
}

''' + named("PlainHandler implements AnyHandler", "PlainHandler", "@Singleton", '@Handler({ value: "plain", note: "declared" })', "@Marker") + named("OtherHandler implements AnyHandler", "OtherHandler", "@Singleton", '@Handler("other")') + '''
@Singleton
export class PlainConsumer {
    @Inject @Handler({ value: "plain", priority: 1, note: "written" }) same!: PlainHandler;
    @Inject @Marker marked!: PlainHandler;

    constructor(@Handler("plain") private readonly handler: PlainHandler, @Handler("plain") private readonly handlers: PlainHandler[]) {
    }

    names(): string {
        return [this.handler, ...this.handlers, this.same, this.marked].map(each => each.name()).join(" ") + " " + (this.handler === this.handlers[0] && this.handler === this.same);
    }
}

'''

    void "a replacement satisfies the qualifier of the bean it replaces"() {
        given:
        ApplicationContext context = buildContext(HANDLER + named("MockHandler extends PlainHandler", "MockHandler", "@Singleton", "@Replaces(PlainHandler)"))
        def loader = context.classLoader
        def handlerType = loader.loadClass("app.PlainHandler")
        def anyHandler = loader.loadClass("app.AnyHandler")
        def mockType = loader.loadClass("app.MockHandler")
        def qualifier = { Map<String, Object> members ->
            def builder = AnnotationValue.builder(loader.loadClass("app.Handler"))
            members.each { String name, Object value -> builder.member(name, value) }
            Qualifiers.byAnnotation(AnnotationMetadata.EMPTY_METADATA, builder.build())
        }
        def plain = qualifier(value: "plain")

        expect: "where it is injected, whether or not a default is written, and whatever a member that does not bind says"
        getBean(context, "app.PlainConsumer").names() == "MockHandler MockHandler MockHandler MockHandler true"

        and: "and where it is looked up"
        context.getBean(handlerType, plain).is(context.getBean(mockType))
        context.containsBean(handlerType, plain)
        context.findBean(handlerType, plain).isPresent()
        context.getBeansOfType(handlerType, plain)*.class == [mockType]
        context.getBeanDefinitions(handlerType, plain)*.beanType == [mockType]
        context.getBean(handlerType, Qualifiers.byStereotype(loader.loadClass("app.Marker"))).class == mockType
        context.getBeansOfType(anyHandler, qualifier(value: "plain", note: "written"))*.class == [mockType]
        context.getBeansOfType(anyHandler, qualifier(value: "plain", priority: 2)).isEmpty()

        and: "a wider type resolves the same way and other qualifiers are unaffected"
        context.getBean(anyHandler, plain).class == mockType
        context.getBean(anyHandler, qualifier(value: "other")).name() == "OtherHandler"
        context.getBeansOfType(anyHandler, qualifier(value: "other", note: "written"))*.name() == ["OtherHandler"]
        context.getBeansOfType(anyHandler, qualifier(value: "another", note: "declared")).isEmpty()
        context.getBeansOfType(anyHandler).size() == 2

        cleanup:
        context.close()
    }

    void "a replacement keeps its own qualifier, and the end of a chain satisfies that of the first bean"() {
        given:
        ApplicationContext context = buildContext(HANDLER + more)
        def loader = context.classLoader
        def handlerType = loader.loadClass("app.PlainHandler")
        def qualifier = { String value -> Qualifiers.byAnnotation(AnnotationMetadata.EMPTY_METADATA, AnnotationValue.builder(loader.loadClass("app.Handler")).value(value).build()) }

        expect:
        getBean(context, "app.PlainConsumer").names() == "$last $last $last $last true"
        names(context.getBeansOfType(handlerType)) == [last]
        own == null || context.getBean(handlerType, qualifier("plain")).is(context.getBean(handlerType, qualifier(own)))

        cleanup:
        context.close()

        where:
        more                                                                                                                                                                                               | last           | own
        named("MockHandler extends PlainHandler", "MockHandler", "@Singleton", '@Handler("mock")', "@Replaces(PlainHandler)")                                                                                | "MockHandler"  | "mock"
        named("MiddleHandler extends PlainHandler", "MiddleHandler", "@Singleton", "@Replaces(PlainHandler)") + named("MockHandler extends MiddleHandler", "MockHandler", "@Singleton", "@Replaces(MiddleHandler)") | "MockHandler"  | null
        named("MiddleHandler extends PlainHandler", "MiddleHandler", "@Singleton", "@Replaces(PlainHandler)") + named("MockHandler extends MiddleHandler", "MockHandler", "@Singleton", "@Replaces(MiddleHandler)") + named("FinalHandler extends MockHandler", "FinalHandler", "@Singleton", "@Replaces(MockHandler)") | "FinalHandler" | null
    }

    void "a replacement does not take on the type arguments of the bean it replaces"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export interface Foo<T> {
    name(): string;
    accept(value: T): void;
}

@Singleton
@Named("string")
export class StringFoo implements Foo<string> {
    name(): string {
        return "StringFoo";
    }

    accept(value: string): void {
    }
}

@Singleton
@Replaces(StringFoo)
export class IntegerFoo implements Foo<int> {
    name(): string {
        return "IntegerFoo";
    }

    accept(value: int): void {
    }
}
''')
        def foo = context.classLoader.loadClass("app.Foo")

        expect: "only the declared qualifier is inherited, and its name ignores case"
        names(context.getBeansOfType(foo, Qualifiers.byName("string"))) == ["IntegerFoo"]
        names(context.getBeansOfType(foo, Qualifiers.byName("String"))) == ["IntegerFoo"]
        context.getBeansOfType(foo, Qualifiers.byName("other")).isEmpty()
        names(context.getBeansOfType(foo, Qualifiers.byTypeArguments(Integer))) == ["IntegerFoo"]
        context.getBeansOfType(foo, Qualifiers.byTypeArguments(String)).isEmpty()
        context.getBeansOfType(foo, Qualifiers.byQualifiers(Qualifiers.byName("string"), Qualifiers.byTypeArguments(String))).isEmpty()

        cleanup:
        context.close()
    }

    void "a configuration class that extends another replaces it"() {
        given:
        ApplicationContext context = buildContext('''
import { ConfigurationProperties, Replaces } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

export enum Foo {
    BAR = "BAR",
    BAZ = "BAZ",
    AUTO_ADDED_A1 = "AUTO_ADDED_A1",
    AUTO_ADDED_A2 = "AUTO_ADDED_A2"
}

@ConfigurationProperties("test.props")
export class A1ConfigProperties {
    foos: Foo[] = [];

    all(): Foo[] {
        return [...this.foos, Foo.AUTO_ADDED_A1];
    }
}

@Replaces(A1ConfigProperties)
@Singleton
@ConfigurationProperties("test.props")
export class A2ConfigProperties extends A1ConfigProperties {
    all(): Foo[] {
        return [...super.all(), Foo.AUTO_ADDED_A2];
    }
}

@Singleton
export class Reader {
    constructor(private readonly configuration: A1ConfigProperties) {
    }

    read(): string {
        return this.configuration.all().join(" ") + " " + (this.configuration instanceof A2ConfigProperties);
    }
}
''', ["test.props.foos": "BAR"])
        def type = context.classLoader.loadClass("app.A1ConfigProperties")

        expect:
        context.getBeansOfType(type)*.class*.simpleName == ["A2ConfigProperties"]
        context.getBean(type).all()*.name() == ["BAR", "AUTO_ADDED_A1", "AUTO_ADDED_A2"]
        getBean(context, "app.Reader").read() == "BAR AUTO_ADDED_A1 AUTO_ADDED_A2 true"

        cleanup:
        context.close()
    }

    void "a visitor makes methods of a class factory methods that replace those of the class it extends"() {
        given:
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitMethod(MethodElement element, VisitorContext visitorContext) {
                if (element.hasAnnotation("app.TestSpecializes")) {
                    element.annotate(Replaces) {
                        it.member(AnnotationMetadata.VALUE_MEMBER, new AnnotationClassValue<>(element.genericReturnType.name))
                        it.member("factory", new AnnotationClassValue<>(element.declaringType.superType.get().name))
                    }
                }
                if (element.hasAnnotation("app.TestProduces")) {
                    if (!element.declaringType.hasAnnotation(Factory)) {
                        element.declaringType.annotate(Factory)
                    }
                    element.annotate(Bean)
                }
            }
        }]
        ApplicationContext context = buildContext(IMPORTS + '''
export const TestProduces = annotation();
export const TestSpecializes = annotation();

export abstract class PaymentProcessor {
    abstract name(): string;
}

''' + named("CreditCardProcessor extends PaymentProcessor", "credit") + named("MockPaymentProcessor extends PaymentProcessor", "mock") + '''
@Singleton
export class Catalog {
    constructor(private readonly processor: PaymentProcessor) {
    }

    name(): string {
        return this.processor.name();
    }
}

@Singleton
@Factory
export class Shop {
    @TestProduces
    paymentProcessor(): PaymentProcessor {
        return new CreditCardProcessor();
    }
}

@TestSpecializes
@Factory
export class MockShop extends Shop {
    @TestSpecializes
    @TestProduces
    paymentProcessor(): PaymentProcessor {
        return new MockPaymentProcessor();
    }
}
''')

        expect:
        context.getBeanDefinitions(context.classLoader.loadClass("app.PaymentProcessor")).size() == 1
        getBean(context, "app.Catalog").name() == "mock"
        getBean(context, "app.MockShop") != null

        cleanup:
        context.close()
    }
}
