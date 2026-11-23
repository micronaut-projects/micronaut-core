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

import io.micronaut.aop.InterceptorKind
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Mapper
import io.micronaut.context.annotation.Prototype
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.type.Argument
import io.micronaut.core.type.GenericPlaceholder
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ast.beans.BeanElement
import io.micronaut.inject.visitor.BeanElementVisitor
import io.micronaut.typescript.annotation.processing.test.fixture.BeanRecorder
import spock.lang.PendingFeature

/**
 * Which classes of a source are beans, and what their definitions say: the counterpart of the Java
 * {@code AbstractBeanSpec}, {@code BeanElementVisitorSpec}, {@code BeanRegistrationSpec}, {@code MapperVisitorSpec} and
 * of what the Java {@code BeanDefinitionSpec} has beside the one of this package.
 */
class BeanElementSpec extends AbstractTypeScriptTypeElementSpec {

    private static BeanRecorder recorder() {
        return BeanElementVisitor.VISITORS.find { it instanceof BeanRecorder }
    }

    void "a visitor of beans sees the bean of a class and the bean of a factory method"() {
        when:
        buildBeanDefinition("beanelements", "Test", '''
import { Prototype } from "java:io.micronaut.context.annotation";
import { Inject, Named } from "java:jakarta.inject";
import type { Environment } from "java:io.micronaut.context.env";
import type { ConversionService } from "java:io.micronaut.core.convert";
import type { Runnable } from "java:java.lang";

@Prototype
@Named("blah")
export class Test implements Runnable {
    @Inject
    conversionService!: ConversionService;

    @Inject
    setEnvironment(environment: Environment): void {
    }

    run(): void {
    }
}
''')
        BeanElement bean = recorder().seen

        then: "with the points of injection the source has, beside the method the build adds to learn of injected fields"
        recorder().started
        recorder().finished
        bean.scope.get() == Prototype.name
        bean.qualifiers.size() == 1
        bean.injectionPoints.size() >= 2
        bean.declaringClass.name == "beanelements.Test"
        bean.producingElement.name == "beanelements.Test"
        bean.beanTypes*.name.containsAll(["beanelements.Test", "java.lang.Runnable"])

        when:
        buildBeanDefinitions("beanelements", '''
import { Bean, Factory, Prototype } from "java:io.micronaut.context.annotation";
import { Inject } from "java:jakarta.inject";
import type { ConversionService } from "java:io.micronaut.core.convert";

export class Test {
}

@Prototype
@Factory
export class TestFactory {
    @Inject
    conversionService!: ConversionService;

    @Bean
    @Prototype
    test(): Test {
        return new Test();
    }
}
''')
        bean = recorder().seen

        then:
        bean.scope.get() == Prototype.name
        bean.qualifiers.empty
        bean.injectionPoints.empty
        bean.declaringClass.name == "beanelements.TestFactory"
        bean.producingElement.name == "test"
        bean.beanTypes*.name.contains("beanelements.Test")
    }

    void "a visitor of beans adds a bean and leaves one out"() {
        given:
        ApplicationContext context = buildContext(["beanelements/source.ts": '''
import { Prototype } from "java:io.micronaut.context.annotation";

@Prototype
export class Test {
}

@Prototype
export class Excluded {
}
'''])

        expect:
        getBean(context, "beanelements.Test") != null
        context.getBean(String) == "recorded"
        !context.containsBean(context.classLoader.loadClass("beanelements.Excluded"))

        cleanup:
        context.close()
    }

    void "an abstract class is no bean of a collection, and what is annotated with a qualifier or with advice alone"() {
        given:
        String source = '''
import { Value } from "java:io.micronaut.context.annotation";
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Named, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Logged = annotation(Around);

@Singleton
@InterceptorBean(Logged)
export class LoggedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

export interface Rule {
    rule(): string;
}

@Singleton
export abstract class AbstractRule implements Rule {
    @Value("server.host")
    host!: string;

    abstract rule(): string;
}

@Singleton
export class ConcreteRule implements Rule {
    rule(): string {
        return "concrete";
    }
}

@Named("a")
export class Qualified {
}

@Named("a")
export abstract class AbstractQualified {
}

@Logged
export class Advised {
    run(): void {
    }
}

@Logged
export abstract class AbstractAdvised {
    run(): void {
    }
}

@Singleton
export class Test {
    constructor(private readonly list: Rule[]) {
    }

    rules(): string[] {
        return this.list.map(rule => rule.rule());
    }
}
'''
        ApplicationContext context = buildContext(source)
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", source)

        expect:
        getBean(context, "app.Test").rules() == ["concrete"]
        context.getBeansOfType(context.classLoader.loadClass("app.Rule"))*.class*.simpleName == ["ConcreteRule"]

        and: "the definition of an abstract class"
        definitions['$AbstractRule$Definition'].isAbstract()
        definitions['$AbstractRule$Definition'].injectedFields*.name == ["host"]

        and: "a class with a qualifier is a bean, an abstract one is none"
        definitions['$Qualified$Definition'] != null
        !definitions['$Qualified$Definition'].isSingleton()
        definitions['$AbstractQualified$Definition'] == null

        and: "and so is a class with advice"
        definitions['$Advised$Definition'] != null
        definitions['$AbstractAdvised$Definition'] == null

        and: "the target of a proxy is not one bean more"
        context.getBeansOfType(context.classLoader.loadClass("app.Advised")).size() == 1

        cleanup:
        context.close()
    }

    void "the registrations of beans are injected, one, all and by a qualifier"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable, Primary } from "java:io.micronaut.context.annotation";
import type { BeanRegistration } from "java:io.micronaut.context";
import { Inject, Named, Singleton } from "java:jakarta.inject";

export interface Foo {
    name(): string;
}

@Singleton
@Primary
export class Foo1 implements Foo {
    name(): string {
        return "one";
    }
}

@Singleton
@Named("two")
export class Foo2 implements Foo {
    name(): string {
        return "two";
    }
}

@Singleton
export class Test {
    @Inject
    array!: BeanRegistration<Foo>[];
    @Inject
    @Named("two")
    secondary!: BeanRegistration<Foo>;
    private given: BeanRegistration<Foo>[] = [];

    constructor(private readonly all: BeanRegistration<Foo>[], private readonly primary: BeanRegistration<Foo>) {
    }

    @Inject
    setRegistrations(given: BeanRegistration<Foo>[]): void {
        this.given = given;
    }

    @Executable
    primaryName(): string {
        return this.primary.getBean().name();
    }

    @Executable
    secondaryName(): string {
        return this.secondary.getBean().name();
    }

    @Executable
    names(): string[][] {
        const names = (registrations: BeanRegistration<Foo>[]) => registrations.map(registration => registration.getBean().name()).sort();
        return [names(this.all), names(this.array), names(this.given)];
    }
}
''')
        def test = getBean(context, "app.Test")

        expect:
        test.primaryName() == "one"
        test.secondaryName() == "two"
        test.names() == [["one", "two"]] * 3

        cleanup:
        context.close()
    }

    void "a method marked with @Mapper is advised, over the properties of data classes"() {
        given:
        BeanDefinition definition = buildIntroducedBeanDefinition("app", "MyMapper", '''
import { Mapper } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { provided } from "micronaut";

@Introspected
export class TypeA {
    constructor(readonly propA: string, readonly propB: string) {
    }
}

@Introspected
export class TypeB {
    constructor(readonly a: string, readonly b: string) {
    }
}

@Singleton
export abstract class MyMapper {
    @Mapper.Mapping({ from: "typeB.a", to: "propA" })
    @Mapper.Mapping({ from: "b", to: "propB" })
    map(typeB: TypeB): TypeA {
        return provided();
    }
}
''')
        def binding = definition.executableMethods.find { it.name == "map" }.getAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS)

        expect:
        definition.executableMethods.find { it.name == "map" }.hasDeclaredAnnotation(Mapper)
        definition.executableMethods.find { it.name == "map" }.getAnnotationValuesByName(Mapper.Mapping.name).size() == 2
        binding != null
        definition.executableMethods.find { it.name == "map" }.getAnnotationValuesByName(AnnotationUtil.ANN_INTERCEPTOR_BINDING).any {
            it.enumValue("kind", InterceptorKind).orElse(null) == InterceptorKind.INTRODUCTION && it.stringValue().orElse(null) == Mapper.name
        }
    }

    void "a mapping that names what is not there fails the build: #from"() {
        expect:
        buildErrors("app", """
import { Mapper } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { provided } from "micronaut";

@Introspected
export class TypeA {
    constructor(readonly propA: string) {
    }
}

@Introspected
export class TypeB {
    constructor(readonly a: string) {
    }
}

@Singleton
export abstract class MyMapper {
    @Mapper.Mapping({ from: "$from", to: "propA" })
    map(typeB: TypeB): TypeA {
        return provided();
    }
}
""").any { it.contains(message) && it.startsWith("app/source.ts:") }

        where:
        from                | message
        "typeB.nonExistent" | '@Mapping(from="typeB.nonExistent") specifies property nonExistent that doesn\'t exist in type app.TypeB'
        "nonExistent"       | '@Mapping(from="nonExistent") specifies property nonExistent that doesn\'t exist in type app.TypeB'
        "nonExistent.a"     | '@Mapping(from="nonExistent.a") specifies argument nonExistent that doesn\'t exist for method'
    }

    void "an exposed type the bean does not have fails the build: #described"() {
        expect:
        buildErrors("app", """
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

export interface X {
    x(): string;
}

export interface Z {
    z(): string;
}

export class Y implements X {
    x(): string {
        return "";
    }
}

$bean
""").any { it.contains("Bean defines an exposed type [app.$type] that is not implemented by the bean type") }

        where:
        described            | type  | bean
        "a subclass"         | "Sub" | '@Singleton\n@Bean({ typed: Sub })\nexport class Base {\n}\n\nexport class Sub extends Base {\n}'
        "of a factory"       | "Y"   | '@Factory\nexport class Test {\n    @Singleton\n    @Bean({ typed: [Y] })\n    method(): X {\n        return new Y();\n    }\n}'
        "another interface"  | "Z"   | '@Factory\nexport class Test {\n    @Singleton\n    @Bean({ typed: [Z] })\n    method(): Y {\n        return new Y();\n    }\n}'
    }

    private static final String ADVISED_FACTORY = '''
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Logged = annotation(Around);

@Singleton
@InterceptorBean(Logged)
export class LoggedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return `logged ${context.proceed()}`;
    }
}

export interface X {
    x(): string;
}

export class Y implements X {
    x(): string {
        return "y";
    }
}

@Factory
export class Test {
    @Singleton
    @Bean({ typed: [X] })
    @Logged
    method(): Y {
        return new Y();
    }
}
'''

    void "a factory method with advice exposes the interface it says"() {
        expect:
        buildBeanDefinitions("app", ADVISED_FACTORY)['$Test$Method0$Definition$Intercepted$Definition'].exposedTypes*.simpleName == ["X"]
    }

    @PendingFeature(reason = "An event loop asks the context for the object the method made by the class it returns, which the bean does not expose")
    void "a bean of a factory method with advice that exposes an interface alone is called"() {
        given:
        ApplicationContext context = buildContext(ADVISED_FACTORY)

        expect:
        context.getBean(context.classLoader.loadClass("app.X")).x() == "logged y"
        !context.containsBean(context.classLoader.loadClass("app.Y"))

        cleanup:
        context?.close()
    }

    @PendingFeature(reason = "A Java collection that holds beans is handed over as an array, whatever Java type the source declares")
    void "beans injected as a Java collection are that collection"() {
        given:
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { Collection } from "java:java.util";

@Singleton
export class Foo {
}

@Singleton
export class Test {
    constructor(private readonly foos: Collection<Foo>) {
    }

    size(): number {
        return this.foos.size();
    }
}
''')

        expect:
        getBean(context, "app.Test").size() == 1

        cleanup:
        context?.close()
    }

    void "a bean has the type arguments of the interfaces of its class, where a variable is bound none is left"() {
        given:
        ApplicationContext context = buildContext('''
import { Introduction } from "java:io.micronaut.aop";
import { DefaultScope, Prototype, Secondary } from "java:io.micronaut.context.annotation";
import { Order } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { ArrayList, HashSet } from "java:java.util";
import { annotation } from "micronaut";
import type { long } from "micronaut";

export interface Serializer<T> {
    write(value: T): string;
}

export interface Deserializer<T> {
    read(text: string): T | null;
}

export interface Serde<T> extends Serializer<T>, Deserializer<T> {
}

@Singleton
export class Test implements Serde<object> {
    write(value: object): string {
        return "";
    }

    read(text: string): object | null {
        return null;
    }
}

@Singleton
@Order(-100)
export class ArrayListTest<E> implements Serde<ArrayList<E>> {
    write(value: ArrayList<E>): string {
        return "";
    }

    read(text: string): ArrayList<E> | null {
        return null;
    }
}

@Singleton
export class SetTest<E> implements Serde<HashSet<E>> {
    write(value: HashSet<E>): string {
        return "";
    }

    read(text: string): HashSet<E> | null {
        return null;
    }
}

export const MyIntroductionBean = annotation(Introduction, DefaultScope(Prototype));

export interface AInterface<K, V> {
    get(k: K, v: V): string;
}

@MyIntroductionBean
@Secondary
export class AImplementation implements AInterface<long, string> {
    get(k: long, v: string): string {
        return v + k;
    }
}
''')
        BeanDefinition definition = getBeanDefinition(context, "app.Test")
        Class<?> deserializer = context.classLoader.loadClass("app.Deserializer")

        expect:
        ["app.Serde", "app.Serializer", "app.Deserializer"].every {
            Argument argument = definition.getTypeArguments(it)[0]
            !argument.isTypeVariable() && !(argument instanceof GenericPlaceholder) && argument.type == Object
        }

        and: "so the bean of a type with arguments is found"
        def list = context.getBean(Argument.of(deserializer, Argument.listOf(String)))
        list.getClass().simpleName == "ArrayListTest"
        list.is(context.getBean(Argument.of(deserializer, Argument.of(Collection, String))))

        and: "an introduced class has them too"
        BeanDefinition introduced = context.getBeanDefinition(context.classLoader.loadClass("app.AInterface"))
        introduced.getTypeArguments(context.classLoader.loadClass("app.AInterface"))*.type == [Long, String]

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "Sourcegen takes the last part of a package that starts with an uppercase letter for a class")
    void "a package with uppercase letters"() {
        expect:
        buildBeanDefinition(["test/A/source.ts": '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class TestBean {
}
'''], "test.A.TestBean") != null
    }

    void "a method that is executed on startup"() {
        given:
        BeanDefinition definition = buildBeanDefinition(["app/source.ts": '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class MyService {
    simple(): void {
    }

    @Executable
    abc(): void {
    }

    @Executable({ processOnStartup: true })
    xyz(): void {
    }
}
'''], "app.MyService")

        expect:
        definition.executableMethods*.name as Set == ["abc", "xyz"] as Set
        definition.requiresMethodProcessing()
        definition.findMethod("xyz").get().booleanValue("io.micronaut.context.annotation.Executable", "processOnStartup").get()
        !definition.findMethod("abc").get().booleanValue("io.micronaut.context.annotation.Executable", "processOnStartup").orElse(false)
    }

    void "a type that is not there fails the build"() {
        expect:
        buildErrors("app", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
    constructor(unresolved: Unresolved) {
    }
}
''').any { it.contains("TS2304") && it.contains("Unresolved") }
    }

    void "an interface is no bean"() {
        expect:
        buildBeanDefinitions("app", '''
export interface MyEntityController {
    find(): string;
}
''').keySet().every { it.contains('FunctionTypes') }
    }
}
