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
import io.micronaut.context.annotation.EachBean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.exceptions.BeanContextException
import io.micronaut.context.exceptions.DependencyInjectionException
import io.micronaut.context.exceptions.NonUniqueBeanException
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.type.Argument
import io.micronaut.core.type.TypeInformation
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.VisitorContext
import jakarta.inject.Singleton

/**
 * What a factory written in TypeScript makes: the definitions of its beans, their scopes and their qualifiers.
 */
class FactoryBeanSpec extends AbstractTypeScriptTypeElementSpec {

    private Map<String, AnnotationMapper> mappers = [:]

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mappers[annotationName] == null ? [] : [mappers[annotationName]]
    }

    private static Class<?> type(ApplicationContext context, String name) {
        return context.classLoader.loadClass("app." + name)
    }

    private static BeanDefinition<?> made(ApplicationContext context, String name) {
        return context.getBeanDefinitions(type(context, name)).find { it.declaringType.present && it.declaringType.get().simpleName.contains("Factory") }
    }

    void "a bean of a method, of a static method and of a field, with the description of where it is made"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Context, Factory, Prototype } from "java:io.micronaut.context.annotation";
import { Inject, Named, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export class Bar1 {
    name(): string {
        return "method";
    }
}

export class Bar2 {
    name(): string {
        return "static";
    }
}

export class Bar3 {
    name(): string {
        return "field";
    }
}

export class Bootstrap {
    name(): string {
        return "context";
    }
}

@Factory
export class TestFactory {
    @Bean
    @Prototype
    bar(): Bar1 {
        return new Bar1();
    }

    @Bean
    @Prototype
    static barStatic(): Bar2 {
        return new Bar2();
    }

    @Bean
    @Prototype
    barField = new Bar3();

    @Bean
    @Context
    bootstrap(): Bootstrap {
        return new Bootstrap();
    }

    @Bean
    @Named("total")
    total(): int {
        return 10;
    }
}

@Singleton
export class MyBean {
    @Inject
    @Named("total")
    totalFromField!: int;

    constructor(@Named private readonly total: int, private readonly bar1: Bar1, private readonly bar2: Bar2, private readonly bar3: Bar3) {
    }

    read(): string {
        return `${this.total} ${this.totalFromField} ${this.bar1.name()} ${this.bar2.name()} ${this.bar3.name()}`;
    }
}
''')

        expect:
        made(context, "Bar1").getBeanDescription(TypeInformation.TypeFormat.SHORTENED) == "@i.m.c.a.Prototype a.Bar1 a.TestFactory.bar()"
        made(context, "Bar2").getBeanDescription(TypeInformation.TypeFormat.SHORTENED) == "@i.m.c.a.Prototype a.Bar2 a.TestFactory.barStatic()"
        ["Bar1", "Bar2", "Bar3"].every { made(context, it).scope.get() == Prototype }
        ["Bar1": "method", "Bar2": "static", "Bar3": "field", "Bootstrap": "context"].every { String name, String expected -> context.getBean(type(context, name)).name() == expected }
        made(context, "Bootstrap").isContextScope()
        getBean(context, "app.MyBean").read() == "10 10 method static field"

        cleanup:
        context.close()
    }

    void "the scope and the qualifier of a method come before those of the class it returns"() {
        given:
        java('''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Remarked {
}
''')
        mappers["beside.Remarked"] = new NamedAnnotationMapper() {
            @Override
            String getName() {
                return "beside.Remarked"
            }

            @Override
            List<AnnotationValue<?>> map(AnnotationValue annotation, VisitorContext visitorContext) {
                return [AnnotationValue.builder("beside.Mapped").build()]
            }
        }
        ApplicationContext context = buildContext('''
import { Remarked } from "java:beside";
import { Bean, Factory, Prototype } from "java:io.micronaut.context.annotation";
import { Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Abc = annotation(Qualifier);
export const Xyz = annotation(Qualifier);
export const Some = annotation(Qualifier);

@Abc @Singleton export class Bar1 {}
@Abc export class Bar2 {}
@Abc export class Bar3 {}
@Abc @Singleton export class Bar4 {}
@Abc @Singleton export class Bar5 {}
@Abc @Singleton export class Bar6 {}
@Abc @Singleton export class Bar7 {}
@Abc @Singleton @Remarked export class Bar8 {}

@Some
@Factory
export class TestFactory {
    @Bean @Prototype bar1(): Bar1 { return new Bar1(); }
    @Bean @Singleton bar2(): Bar2 { return new Bar2(); }
    @Bean @Xyz bar3(): Bar3 { return new Bar3(); }
    @Bean bar4(): Bar4 { return new Bar4(); }
    @Bean @Xyz bar5(): Bar5 { return new Bar5(); }
    @Bean @Xyz @Prototype bar6(): Bar6 { return new Bar6(); }
    @Remarked @Bean @Xyz @Prototype bar7(): Bar7 { return new Bar7(); }
    @Bean @Xyz @Prototype bar8(): Bar8 { return new Bar8(); }
}
''')
        def described = { String name ->
            BeanDefinition<?> definition = made(context, name)
            [definition.scope.orElse(null)?.simpleName, definition.declaredQualifier?.toString(), definition.getAnnotationNamesByStereotype(AnnotationUtil.SCOPE).size()]
        }

        expect:
        described("Bar1") == ["Prototype", null, 1]
        described("Bar2") == ["Singleton", null, 1]
        described("Bar3") == [null, "@Xyz", 0]
        described("Bar4") == ["Singleton", "@Abc", 1]
        described("Bar5") == [null, "@Xyz", 0]
        described("Bar6") == ["Prototype", "@Xyz", 1]
        described("Bar7") == ["Prototype", "@Xyz", 1]
        described("Bar8") == ["Prototype", "@Xyz", 1]
        made(context, "Bar2").singleton
        made(context, "Bar4").singleton
        made(context, "Bar7").hasAnnotation("beside.Mapped")
        made(context, "Bar8").hasAnnotation("beside.Mapped")

        cleanup:
        context.close()
    }

    void "values of many types are beans by a qualifier, injected in the factory too"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Named, Qualifier, Singleton } from "java:jakarta.inject";
import { DayOfWeek, LocalTime } from "java:java.time";
import { BigDecimal } from "java:java.math";
import { annotation } from "micronaut";
import type { int, long } from "micronaut";

export const Xyz = annotation(Qualifier);

export enum TestEnum {
    ONE = "one",
    TWO = "two"
}

@Factory
export class TestFactory {
    @Bean @Xyz static val1(): string { return "val1"; }
    @Bean @Xyz val2(): number { return 789; }
    @Bean @Xyz val3(): LocalTime { return LocalTime.MIDNIGHT; }
    @Bean @Xyz val4(): boolean { return true; }
    @Bean @Xyz val5(): BigDecimal { return BigDecimal.TEN; }
    @Bean @Xyz val6(): long { return 123; }
    @Bean @Xyz val7(): bigint { return 5n; }
    @Bean @Named val8(): int[] { return [1, 2, 3]; }
    @Singleton day(): DayOfWeek { return DayOfWeek.MONDAY; }
    @Singleton testEnum(): TestEnum { return TestEnum.TWO; }

    @Bean
    @Named("all")
    all(@Xyz one: string, @Xyz two: number, @Xyz three: LocalTime, @Xyz four: boolean, @Xyz five: BigDecimal, @Xyz six: long, @Xyz seven: bigint, @Named val8: int[],
        testEnum: TestEnum): string {
        return [one, two, three, four, five, six, seven, val8.length, testEnum].join(" ");
    }
}

@Singleton
export class MyBean {
    constructor(@Named("all") readonly all: string, private readonly day: DayOfWeek) {
    }

    read(): string {
        return this.all + " " + this.day;
    }
}
''')

        expect:
        getBean(context, "app.MyBean").read() == "val1 789 00:00 true 10 123 5 3 two MONDAY"
        context.getBean(java.time.DayOfWeek) == java.time.DayOfWeek.MONDAY
        context.getBean(type(context, "TestEnum")).name() == "TWO"

        cleanup:
        context.close()
    }

    void "what a factory makes is destroyed by the method that is named, also an inherited one"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory, Prototype } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export class AbstractBar {
    constructor(private readonly recorder: Recorder) {
    }

    close(): void {
        this.recorder.record("inherited");
    }
}

export class Bar1 extends AbstractBar {
}

export class Bar2 {
    constructor(private readonly recorder: Recorder) {
    }

    stop(): void {
        this.recorder.record("own");
    }
}

@Factory
export class TestFactory {
    constructor(private readonly recorder: Recorder) {
    }

    @Bean({ preDestroy: "close" })
    @Singleton
    bar1(): Bar1 {
        return new Bar1(this.recorder);
    }

    @Bean({ preDestroy: "stop" })
    @Singleton
    bar2(): Bar2 {
        return new Bar2(this.recorder);
    }
}
''')
        def recorder = new io.micronaut.typescript.annotation.processing.test.fixture.Recorder()
        context.registerSingleton(recorder)
        def bar1 = context.getBean(type(context, "Bar1"))
        def bar2 = context.getBean(type(context, "Bar2"))

        when:
        context.destroyBean(bar1)
        context.destroyBean(bar2)

        then:
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") }.toSet() == ["inherited", "own"] as Set

        cleanup:
        context.close()
    }

    void "the metadata of a bean for each, of the class that is returned and of a name that is a constant"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, EachBean, Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";

@Singleton
export class Configuration {
}

@Singleton
export class Product {
    shutdown(): void {
    }
}

export class Named1 {
}

@Factory
export class ProductFactory {
    static readonly NAME = "testing123";

    @EachBean(Configuration)
    @Bean({ preDestroy: "shutdown" })
    product(configuration: Configuration): Product {
        return new Product();
    }

    @Bean
    @Singleton
    @Named(ProductFactory.NAME)
    named(): Named1 {
        return new Named1();
    }
}
''')
        BeanDefinition<?> product = made(context, "Product")

        expect:
        product.hasStereotype(Factory)
        !product.hasDeclaredAnnotation(Factory)
        product.hasDeclaredAnnotation(Bean)
        product.hasDeclaredAnnotation(EachBean)
        context.getBeanDefinition(type(context, "Named1"), Qualifiers.byName("testing123")).stringValue(AnnotationUtil.NAMED).get() == "testing123"

        cleanup:
        context.close()
    }

    void "a method that declares no return type makes a bean of what the compiler infers, and one that is async a bean of its promise"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory, Prototype } from "java:io.micronaut.context.annotation";

export class Bar1 {
    name(): string {
        return "inferred";
    }
}

export class Bar2 {
    name(): string {
        return "promised";
    }
}

@Factory
export class TestFactory {
    @Bean
    @Prototype
    bar() {
        return new Bar1();
    }

    @Bean
    @Prototype
    async later() {
        return new Bar2();
    }
}
''')

        expect:
        context.getBean(type(context, "Bar1")).name() == "inferred"
        !context.containsBean(type(context, "Bar2"))
        context.getBean(java.util.concurrent.CompletionStage).toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS).name() == "promised"

        cleanup:
        context.close()
    }

    void "a method that returns null fails the bean"() {
        given:
        ApplicationContext context = buildContext('''
import { Factory, Parameter, Prototype } from "java:io.micronaut.context.annotation";

export class Product {
}

@Factory
export class ProductFactory {
    @Prototype
    product(@Parameter name: string): Product {
        return null!;
    }
}
''')

        when:
        context.createBean(type(context, "Product"), "test")

        then:
        thrown(BeanContextException)

        cleanup:
        context.close()
    }

    void "an implicit name is that of the method, of the field, of the parameter"() {
        given:
        ApplicationContext context = buildContext('''
import { Factory, Primary } from "java:io.micronaut.context.annotation";
import { Inject, Named, Singleton } from "java:jakarta.inject";

export abstract class Foo {
    abstract name(): string;
}

export class NamedFoo extends Foo {
    constructor(private readonly called: string) {
        super();
    }

    name(): string {
        return this.called;
    }
}

@Factory
export class TestFactory {
    @Singleton
    @Named
    foo1(): Foo {
        return new NamedFoo("one");
    }

    @Singleton
    @Primary
    @Named
    fooPrimary(): Foo {
        return new NamedFoo("primary");
    }

    @Singleton
    @Named
    getFooGetter(): Foo {
        return new NamedFoo("getter");
    }
}

@Singleton
export class Test {
    @Named @Inject foo1!: Foo;
    @Named("foo1") @Inject anotherFoo1!: Foo;
    @Inject fooDefault!: Foo;
    @Named @Inject fooPrimary!: Foo;
    @Named("fooGetter") @Inject getter!: Foo;
    private foo1Method = "";

    constructor(@Named private readonly foo1Constructor: Foo | null, @Named("foo1") private readonly explicit: Foo) {
    }

    @Inject
    setFoo(@Named foo1: Foo): void {
        this.foo1Method = foo1.name();
    }

    read(): string {
        return `${this.explicit.name()} ${this.foo1Method} ${this.foo1Constructor}`;
    }
}
''')
        def bean = getBean(context, "app.Test")

        expect:
        [bean.foo1, bean.anotherFoo1, bean.fooDefault, bean.fooPrimary, bean.getter]*.name() == ["one", "one", "primary", "primary", "getter"]
        bean.read() == "one one null"

        cleanup:
        context.close()
    }

    void "a method that returns a list makes the beans of it"() {
        given:
        ApplicationContext context = buildContext('''
import { Any, Bean, Factory } from "java:io.micronaut.context.annotation";
import type { BeanProvider } from "java:io.micronaut.context";
import { Inject, Qualifier, Singleton } from "java:jakarta.inject";
import type { Set as JavaSet } from "java:java.util";
import { annotation } from "micronaut";

export const All = annotation(Qualifier);
export const WishList = annotation(Qualifier);

export class Product {
    constructor(private readonly called: string) {
    }

    name(): string {
        return this.called;
    }
}

@Factory
export class Shop {
    @SCOPE @All
    getAllProducts(): Product[] {
        return [new Product("one"), new Product("two"), new Product("three")];
    }

    @SCOPE @WishList
    getWishList(): Product[] {
        return [new Product("four"), new Product("five")];
    }
}

@Singleton
export class Catalogue {
    @All @Inject all!: Product[];
    @WishList @Inject wishlist!: JavaSet<Product>;
    @Any @Inject provider!: BeanProvider<Product>;

    names(): string {
        return this.all.map(product => product.name()).join(" ") + " " + [...this.wishlist].map(product => product.name()).sort().join(" ");
    }
}
'''.replace("SCOPE", scope))
        def product = type(context, "Product")
        def wished = Qualifiers.byStereotype("app.WishList")
        def bean = getBean(context, "app.Catalogue")

        expect:
        context.getBeanDefinitions(type(context, "Shop")).size() == 1
        context.getBeanDefinitions(type(context, "Shop"), wished).size() == 0
        bean.wishlist*.name() as Set == ["four", "five"] as Set
        bean.all*.name() == ["one", "two", "three"]
        bean.provider.stream().count() == 5
        bean.names() == "one two three five four"
        context.containsBean(product)

        when:
        context.getBean(product)

        then:
        thrown(NonUniqueBeanException)

        when:
        context.getBean(product, wished)

        then:
        thrown(NonUniqueBeanException)

        when: "the list is asked for"
        List beans = context.getBean(Argument.listOf(product), wished)

        then:
        beans*.name() as Set == ["four", "five"] as Set
        scope == "Bean" || beans.is(context.getBean(Argument.listOf(product), wished))

        cleanup:
        context.close()

        where:
        scope << ["Bean", "Singleton"]
    }

    void "a method with type variables makes what the injection point asks for"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import type { ArgumentInjectionPoint } from "java:io.micronaut.inject";
import { Inject, Singleton } from "java:jakarta.inject";
import { CharSequence, StringBuilder } from "java:java.lang";
import type { int } from "micronaut";

export interface BaseCache<K, V> {
    types(): string;
    put(key: K, value: V): void;
}

export interface Cache<K, V> extends BaseCache<K, V> {
}

export class CacheImpl<K, V> implements Cache<K, V> {
    constructor(private readonly keyType: string, private readonly valueType: string) {
    }

    types(): string {
        return this.keyType + " " + this.valueType;
    }

    put(key: K, value: V): void {
    }
}

@Factory
export class CacheFactory {
    @Bean
    buildCache<K extends CharSequence, V>(point: ArgumentInjectionPoint<any, any>): Cache<K, V> {
        const variable = (name: string) => point.asArgument().getTypeVariable(name).get().getType().getSimpleName();
        return new CacheImpl<K, V>(variable("K"), variable("V"));
    }
}

@Singleton
export class MyBean {
    @Inject fieldInject!: Cache<string, int>;
    @Inject fieldInjectBase!: BaseCache<string, int>;
    private methodInject = "";

    constructor(private readonly constructorInject: Cache<string, boolean>) {
    }

    @Inject
    setCache(methodInject: Cache<StringBuilder, number>): void {
        this.methodInject = methodInject.types();
    }

    read(): string {
        return `${this.constructorInject.types()}, ${this.methodInject}`;
    }
}

@Singleton
export class OtherBean {
    @Inject invalid!: Cache<boolean, int>;
}
''')
        def bean = getBean(context, "app.MyBean")

        expect:
        bean.fieldInject.types() == "String Integer"
        bean.fieldInjectBase.types() == "String Integer"
        bean.read() == "String Boolean, StringBuilder Double"

        when: "the key is not within the bound"
        getBean(context, "app.OtherBean")

        then:
        def e = thrown(DependencyInjectionException)
        e.message.contains("No bean of type [app.Cache<java.lang.Boolean,java.lang.Integer>] exists")

        cleanup:
        context.close()
    }

    void "a value of the configuration is the parameter of a method"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory, Value } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

export class A {
    constructor(private readonly number: int) {
    }

    port(): int {
        return this.number;
    }
}

export class B {
    constructor(private readonly a: A, private readonly number: int) {
    }

    ports(): string {
        return this.a.port() + " " + this.number;
    }
}

@Factory
export class MyBean {
    @Bean
    newA(@Value("${foo.bar}") port: int): A {
        return new A(port);
    }

    @Bean
    newB(a: A, @Value("${foo.bar}") port: int): B {
        return new B(a, port);
    }
}
''', ["foo.bar": "8080"])

        expect:
        context.getBean(type(context, "A")).port() == 8080
        context.getBean(type(context, "B")).ports() == "8080 8080"
        context.getBeanDefinition(type(context, "MyBean")).hasAnnotation(Factory)

        cleanup:
        context.close()
    }

    void "a default implementation is taken where there are several candidates"() {
        given:
        ApplicationContext context = buildContext('''
import { DefaultImplementation } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@DefaultImplementation(TestImpl)
export abstract class Test {
    abstract name(): string;
}

@Singleton
export class TestImpl extends Test {
    name(): string {
        return "default";
    }
}

@Singleton
export class TestImpl2 extends Test {
    name(): string {
        return "secondary";
    }
}
''')

        expect:
        getBeanDefinition(context, "app.TestImpl").defaultImplementation.name == "app.TestImpl"
        getBeanDefinition(context, "app.TestImpl2").defaultImplementation.name == "app.TestImpl"
        !getBeanDefinition(context, "app.TestImpl2").hasDeclaredAnnotation(io.micronaut.context.annotation.DefaultImplementation)
        getBean(context, "app.Test").name() == "default"

        cleanup:
        context.close()
    }
}
