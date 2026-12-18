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
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.context.expressions.AbstractEvaluatedExpression
import io.micronaut.context.expressions.DefaultExpressionEvaluationContext
import io.micronaut.core.expressions.EvaluatedExpressionReference
import io.micronaut.expressions.util.EvaluatedExpressionsUtils
import io.micronaut.inject.annotation.EvaluatedAnnotationValue
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.Element
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.PrimitiveElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.scheduling.annotation.Scheduled
import spock.lang.PendingFeature

/**
 * An evaluated expression in the value of a decorator: where it may be written, and what it refers to.
 * The language of the expressions is compiled by code that every language shares.
 */
class EvaluatedExpressionSpec extends AbstractTypeScriptTypeElementSpec {

    private Map<String, ClassElement> types = [:]

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new TypeElementVisitor<Object, Object>() {
            @Override
            void start(VisitorContext visitorContext) {
                visitorContext.getClassElement("app.Context").ifPresent {
                    visitorContext.expressionCompilationContextFactory.registerContextClass(it)
                }
            }

            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                collect(element, context)
            }

            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                collect(element, context)
            }
        }]
    }

    private void collect(Element element, VisitorContext context) {
        def annotation = element.getAnnotation("app.Typed")
        if (annotation != null) {
            EvaluatedExpressionReference reference = annotation.values.get("value") as EvaluatedExpressionReference
            types[reference.annotationValue() as String] = EvaluatedExpressionsUtils.evaluateExpressionType(context, element, reference)
        }
    }

    private static List<String> expressions(ApplicationContext context, String prefix) {
        return context.classLoader.classNames.findAll { String name -> name.startsWith(prefix) }.sort()
    }

    private static Object evaluate(ApplicationContext context, String prefix, Object[] arguments = null) {
        List<String> names = expressions(context, prefix)
        assert names.size() == 1
        def expression = (AbstractEvaluatedExpression) context.classLoader.loadClass(names[0]).newInstance()
        return expression.evaluate(new DefaultExpressionEvaluationContext(null, arguments, context, null))
    }

    void "an expression is injected into fields, a constructor, a method and what a factory makes"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory, Value } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int, JavaOptional } from "micronaut";

@Singleton
export class Context {
    getContextValue(): string {
        return "context value";
    }
}

@Singleton
export class Fields {
    @Value("#{ 15 ^ 2 }")
    private count!: int;

    @Value("#{ 100 }")
    protected boxed!: int | null;

    @Value("#{ T(String).join(',', 'a', 'b', 'c') }")
    text!: string;

    @Value("#{null}")
    private nothing: any;

    @Value("#{ 1.5 }")
    private half!: number;

    all(): any[] {
        return [this.count, this.boxed, this.text, this.nothing ?? "nothing", this.half];
    }
}

@Singleton
export class Parameters {
    private setWrapper: int | null = null;
    private present = "";
    private absent = false;

    constructor(@Value("#{ 25 }") readonly wrapper: int | null, @Value("#{ 23 }") readonly primitive: int, @Value("#{ 'ctor' }") private readonly optional: JavaOptional<string>,
                @Value("#{ null }") private readonly empty: JavaOptional<string>) {
    }

    @Inject
    protected set(@Value("#{ 26 }") wrapper: int | null, @Value("#{ 'method' }") present: JavaOptional<string>, @Value("#{ null }") absent: JavaOptional<string>): void {
        this.setWrapper = wrapper;
        this.present = present.get();
        this.absent = absent.isEmpty();
    }

    all(): any[] {
        return [this.wrapper, this.primitive, this.optional.get(), this.empty.isEmpty(), this.setWrapper, this.present, this.absent];
    }
}

export class Made {
    constructor(readonly wrapper: int | null, readonly primitive: int, readonly contextValue: string, readonly twice: string) {
    }

    all(): any[] {
        return [this.wrapper, this.primitive, this.contextValue, this.twice];
    }
}

@Factory
export class Maker {
    @Bean
    make(@Value("#{ 25 }") wrapper: int | null, @Value("#{ 23 }") primitive: int, @Value("#{ #contextValue }") contextValue: string,
         @Value("#{ contextValue + ' ' + contextValue }") twice: string): Made {
        return new Made(wrapper, primitive, contextValue, twice);
    }
}
''')

        expect:
        getBean(context, "app.Fields").all() == [225, 100, "a,b,c", "nothing", 1.5]
        getBean(context, "app.Fields").text == "a,b,c"
        getBean(context, "app.Parameters").all() == [25, 23, "ctor", true, 26, "method", true]
        getBean(context, "app.Made").all() == [25, 23, "context value", "context value context value"]

        cleanup:
        context?.close()
    }

    void "literals, operators and expressions within a text are compiled by what every language shares"() {
        given:
        ApplicationContext context = buildContext('''
import { Requires, Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

export class Values {
    @Value("#{ 0xFFL }")
    a: any;

    @Value("#{ 19F }")
    b: any;

    @Value("a #{1}#{'b'} #{3}")
    c: any;

    @Value("a#{ null }b")
    d: any;

    @Value("#{ 15 > 10 ? 'a' : 'b' }")
    e: any;

    @Value("#{ '' ?: 'test' }")
    f: any;

    @Value(`#{ 'a' + 'b' } c`)
    g: any;

    @Value("#{ T(Integer).valueOf('10') + 5 % 3 }")
    h: any;

    @Value("#{ 'abc' matches '[a-c]+' && !false }")
    i: any;
}

@Singleton
@Requires({ env: ["#{ 'a' }", "b", "#{ 'c' + 'd' }"] })
export class Texts {
}

@Singleton
@Requires({ env: ["#{ 1 }", "b", "#{ 15l }", "#{ 'c' }"] })
export class Mixed {
}
''')
        def value = { String field -> evaluate(context, 'app.$Values$Expr$field$' + field + '$') }

        expect:
        value("a") == 255L && value("a") instanceof Long
        value("b") == 19f && value("b") instanceof Float
        value("c") == "a 1b 3"
        value("d") == "anullb"
        value("e") == "a"
        value("f") == "test"
        value("g") == "ab c"
        value("h") == 12
        value("i") == true

        and:
        evaluate(context, 'app.$Texts$Expr$') as List == ["a", "b", "cd"]
        evaluate(context, 'app.$Mixed$Expr$') as List == [1, "b", 15L, "c"]

        cleanup:
        context?.close()
    }

    void "an expression reads the environment and beans of the context"() {
        given:
        ApplicationContext context = buildContext('''
import { Value } from "java:io.micronaut.context.annotation";
import { Scheduled } from "java:io.micronaut.scheduling.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Accessed {
    firstValue(): string {
        return "firstValue";
    }

    secondValue(): string {
        return "secondValue";
    }
}

@Singleton
export class Reader {
    @Value("#{ ctx[T(app.Accessed)].firstValue() }")
    first!: string;

    @Value("#{ ctx[app.Accessed].secondValue() }")
    second!: string;

    @Value("#{ ctx[io.micronaut.context.env.Environment].activeNames.contains('test') }")
    active!: boolean;

    @Value("#{ ctx[T(io.micronaut.context.env.Environment)].activeNames.contains('test') }")
    activeToo!: boolean;

    @Value("#{ env['first.property'] }")
    firstProperty!: string;

    @Value("#{ env['second' + '.' + 'property'] }")
    secondProperty!: string;

    @Value("#{ env [ 'third.property' ].toUpperCase() }")
    thirdProperty!: string;

    @Value("#{ env['nullable.property']?.toUpperCase() }")
    nullableProperty!: string | null;
}

@Singleton
export class Job {
    private readonly paused = false;

    @Scheduled({ fixedRate: "${hello.world.rate}", condition: "#{!this.isPaused()}" })
    run(): void {
    }

    isPaused(): boolean {
        return this.paused;
    }
}
''', ["first.property": "firstValue", "second.property": "secondValue", "third.property": "thirdValue", "hello.world.rate": "100s"])
        def reader = getBean(context, "app.Reader")

        expect:
        reader.first == "firstValue"
        reader.second == "secondValue"
        reader.active
        reader.activeToo
        reader.firstProperty == "firstValue"
        reader.secondProperty == "secondValue"
        reader.thirdProperty == "THIRDVALUE"
        reader.nullableProperty == null

        and:
        getBeanDefinition(context, "app.Job").getRequiredMethod("run").getAnnotationValuesByType(Scheduled)[0].stringValue("fixedRate").get() == "100s"

        cleanup:
        context?.close()
    }

    void "a condition of a bean has an expression"() {
        given:
        ApplicationContext context = buildContext('''
import { ConfigurationProperties, Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
@Requires({ env: ["#{ 'test' }"] })
export class InEnvironment {
}

@Singleton
@Requires({ property: "test-property", value: "#{ 'test-value'.toUpperCase() }" })
export class WithValue {
}

@ConfigurationProperties("test")
export class Context {
    enabled = false;
}

@Singleton
@Requires({ property: "test.enabled", value: "#{ #enabled }" })
export class WithContext {
}

@Singleton
@Requires({ property: "test.number", value: "#{ 5 * 2 }" })
export class Without {
}
''', ["test-property": "TEST-VALUE", "test.enabled": false, "test.number": 15])

        expect:
        getBean(context, "app.InEnvironment")
        getBean(context, "app.WithValue")
        getBean(context, "app.WithContext")

        when:
        getBean(context, "app.Without")

        then:
        thrown(NoSuchBeanException)

        cleanup:
        context?.close()
    }

    void "the parameters of a method are compared and concatenated"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable, Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Compared {
    @Executable
    @Requires({ value: "#{ #a > #b }" })
    greater(a: string, b: string): void {
    }

    @Executable
    @Requires({ value: "#{ #a < #b }" })
    less(a: string, b: string): void {
    }

    @Executable
    @Requires({ value: "#{ #a >= #b }" })
    greaterOrEqual(a: string, b: string): void {
    }

    @Executable
    @Requires({ value: "#{ #a <= #b }" })
    lessOrEqual(a: string, b: string): void {
    }

    @Executable
    @Requires({ value: "#{ #a == #b }" })
    equal(a: string, b: string): void {
    }

    @Executable
    @Requires({ value: "#{ #a != #b }" })
    different(a: string, b: string): void {
    }

    @Executable
    @Requires({ value: "#{ #second + 'abc' }" })
    text(first: string, second: string): void {
    }

    @Executable
    @Requires({ value: "#{ #second + 'abc' }" })
    boxed(first: string, second: int | null): void {
    }

    @Executable
    @Requires({ value: "#{ #second + 'abc' }" })
    primitive(first: string, second: int): void {
    }

    @Executable
    @Requires({ value: "#{ #size * 2 }" })
    number(size: number): void {
    }

    @Executable
    @Requires({ value: "#{ #names[1] }" })
    list(names: string[]): void {
    }
}
''')
        def value = { String method, Object... arguments -> evaluate(context, 'app.$Compared$Expr$method$' + method + '$', arguments) }

        expect:
        value("greater", "two", "one") == true
        value("less", "two", "one") == false
        value("greaterOrEqual", "two", "one") == true
        value("lessOrEqual", "two", "one") == false
        value("equal", "two", "one") == false
        value("different", "two", "one") == true
        value("text", "arg0", "arg1") == "arg1abc"
        value("boxed", "arg0", 100) == "100abc"
        value("primitive", "arg0", 100) == "100abc"
        value("number", 1.5d) == 3d
        value("list", ["a", "b"]) == "b"

        cleanup:
        context?.close()
    }

    void "a nested annotation has an expression"() {
        given:
        java('''
package beside;

import io.micronaut.context.annotation.Requires;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Embedded {
    Requires[] requirements() default {};

    Requires requirement();
}
''')
        ApplicationContext context = buildContext('''
import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Embedded } from "java:beside";

@Singleton
@Embedded({ requirements: [Requires({ value: "#{1}" })], requirement: Requires({ value: "#{2}" }) })
export class Holder {
}
''')
        def annotation = getBeanDefinition(context, "app.Holder").getAnnotation("beside.Embedded")
        def requirements = annotation.getAnnotations("requirements", Requires)

        expect:
        annotation instanceof EvaluatedAnnotationValue
        requirements[0] instanceof EvaluatedAnnotationValue
        requirements[0].longValue("value").asLong == 1
        requirements[0].get("value", Long).get() == 1
        requirements[0].get("value", Object).get() == 1
        annotation.getAnnotations("requirements")[0].longValue("value").asLong == 1
        annotation.getAnnotation("requirement", Requires).get().longValue("value").asLong == 2
        annotation.getAnnotation("requirement", Requires).get().get("value", Object).get() == 2

        cleanup:
        context?.close()
    }

    void "this is the bean a method of which is called"() {
        given:
        ApplicationContext context = buildContext('''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Executable, Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

export const Noted = annotation(Around);
export const Note = annotation<{ value: string }>();

@Singleton
@InterceptorBean(Noted)
export class NotedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        const result = context.proceed();
        return context.getMethodName() === "callMe" ? result + " " + context.stringValue(Note).get() : result;
    }
}

@Singleton
@Noted
@Note("#{ this.getNumber() }")
export class Called {
    @Executable
    getNumber(): int {
        return 123;
    }

    @Executable
    callMe(): string {
        return "Abc";
    }
}

@Singleton
export class Stuffed {
    @Executable
    doStuff(@Value("#{1 + 1 + this.myNumber()}") someParam: string): void {
    }

    myNumber(): int {
        return 5;
    }
}
''')
        def bean = getBean(context, "app.Stuffed")
        def value = getBeanDefinition(context, "app.Stuffed").getRequiredMethod("doStuff", String).arguments[0].annotationMetadata.getAnnotation(Value)

        expect:
        getBean(context, "app.Called").callMe() == "Abc 123"
        (value as EvaluatedAnnotationValue).withArguments(bean, "MyValue").stringValue().get() == "7"

        cleanup:
        context?.close()
    }

    void "this is refused where there is no object yet"() {
        expect:
        buildErrors("app", '''
import { Executable, Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class MyBean {
    @Executable
    static doStuffStatic(@Value("#{1 + 1 + this.myNumber()}") someParam: string): void {
    }

    myNumber(): number {
        return 5;
    }
}
''').any { it.contains("Cannot reference 'this'") }
        buildErrors("app", '''
import { Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class MyBean {
    constructor(@Value("#{1 + 1 + this.myNumber()}") readonly someParam: string) {
    }

    myNumber(): number {
        return 5;
    }
}
''').any { it.contains("Cannot reference 'this'") }
    }

    @PendingFeature(reason = "Java does not resolve 'this' at an injection point either: ThisExpressionSpec is pending")
    void "this is the bean a field of which is injected"() {
        given:
        ApplicationContext context = buildContext('''
import { Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Expr {
    @Value("#{ 'test1' }")
    private firstValue!: string;

    @Value("#{ this.firstValue + 'ok' }")
    secondValue!: string;

    getFirstValue(): string {
        return this.firstValue;
    }
}
''')

        expect:
        getBean(context, "app.Expr").secondValue == "test1ok"

        cleanup:
        context?.close()
    }

    void "a field of the bean is no property of it"() {
        expect:
        buildErrors("app", '''
import { Executable, Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Job {
    paused = true;

    @Executable
    run(@Value("#{ this.paused }") paused: boolean): void {
    }
}
''').any { it.contains("Can not find property with name [paused] in class app.Job") }
    }

    void "a property of the bean is read through this"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable, Value } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Job {
    private readonly stopped = true;

    isPaused(): boolean {
        return this.stopped;
    }

    get running(): boolean {
        return true;
    }

    get place(): Place {
        return new Place("here");
    }

    @Executable
    run(@Value("#{ this.paused }") paused: boolean): void {
    }

    @Executable
    go(@Value("#{ this.running }") running: boolean): void {
    }

    @Executable
    deep(@Value("#{ this.place.name }") name: string): void {
    }
}

@Introspected
export class Place {
    constructor(readonly name: string) {
    }
}
''')
        def bean = getBean(context, "app.Job")
        def value = { String method, Class type ->
            def annotation = getBeanDefinition(context, "app.Job").getRequiredMethod(method, type).arguments[0].annotationMetadata.getAnnotation(Value)
            (annotation as EvaluatedAnnotationValue).withArguments(bean, null as Object)
        }

        expect:
        value("run", boolean).booleanValue().get()
        value("go", boolean).booleanValue().get()
        value("deep", String).stringValue().get() == "here"

        cleanup:
        context?.close()
    }

    void "the type of an expression on a class and on a method"() {
        when:
        buildTypeScriptClassLoader("app", '''
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

export const Typed = annotation<{ value: string }>();

@Singleton
@Typed("#{ 1 }")
export class First {
}

@Singleton
@Typed("#{ 'str' }")
export class Second {
    @Typed("#{ 'strX' }")
    text(): void {
    }

    @Typed("#{ #count + 1 }")
    parameter(count: int): void {
    }

    @Typed("#{ this }")
    self(): void {
    }
}
''')

        then:
        types["#{ 1 }"] == PrimitiveElement.INT
        types["#{ 'str' }"].name == "java.lang.String"
        types["#{ 'strX' }"].name == "java.lang.String"
        types["#{ #count + 1 }"] == PrimitiveElement.INT
        types["#{ this }"].name == "app.Second"
    }
}
