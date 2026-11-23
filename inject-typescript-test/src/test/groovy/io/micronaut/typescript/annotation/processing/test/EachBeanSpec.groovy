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
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.annotation.ConfigurationReader
import io.micronaut.context.annotation.Property
import io.micronaut.context.env.PropertySource
import io.micronaut.context.env.SystemPropertiesPropertySource
import io.micronaut.context.exceptions.BeanContextException
import io.micronaut.context.exceptions.DependencyInjectionException
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.context.exceptions.NonUniqueBeanException
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.qualifiers.PrimaryQualifier
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.lang.PendingFeature

/**
 * Beans there is one of for each entry of the configuration, or for each bean of another type.
 */
class EachBeanSpec extends AbstractTypeScriptTypeElementSpec {

    // the Java bean the TypeScript beans are given, which has to be there before the application starts
    private final Recorder recorder = new Recorder()
    private PropertySource propertySource
    private Integer eventLoops

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.singletons(recorder)
        if (propertySource != null) {
            contextBuilder.propertySources(propertySource)
        }
        if (eventLoops != null) {
            contextBuilder.properties(["micronaut.typescript.event-loops": eventLoops])
        }
    }

    private List<String> recorded() {
        List<String> calls = recorder.recorded().collect { it.replaceAll(/ on .*/, "") }.sort()
        return calls
    }

    private static final Map<String, Object> DATA_SOURCES = ["mydatasources.default.xyz": "111", "mydatasources.foo.xyz": "111", "mydatasources.bar.xyz": "111"]

    void "the definition has the properties of each entry, also those of the data classes it extends"() {
        given:
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", '''
import { ConfigurationProperties, EachProperty } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Parent {
    parentTest: string | null = null;
}

@EachProperty("foo")
export class MyProperties extends Parent {
    fieldTest = "unconfigured";
    readonly fixed = "fixed";
    private hidden = "hidden";

    read(): string {
        return this.hidden;
    }
}

@ConfigurationProperties("foo.*.baz")
export class ChildConfig {
    stuff: string | null = null;
}
''')
        def bound = { String name ->
            definitions[name].injectedMethods.findAll { it.name.startsWith("set") }.collectEntries { [it.name, it.annotationMetadata.stringValue(Property, "name").get()] }
        }

        expect:
        definitions['$MyProperties$Definition'].isIterable()
        definitions['$MyProperties$Definition'].stringValue(ConfigurationReader, "prefix").get() == "foo.*"
        bound('$MyProperties$Definition') == [setParentTest: "foo.*.parent-test", setFieldTest: "foo.*.field-test"]
        bound('$ChildConfig$Definition') == [setStuff: "foo.*.baz.stuff"]
    }

    void "a subclass that replaces the class binds under the same prefix"() {
        given:
        ApplicationContext context = buildContext('''
import { EachProperty, Parameter, Replaces } from "java:io.micronaut.context.annotation";

@EachProperty("services")
export class ServiceConfig {
    url: string | null = null;

    constructor(@Parameter readonly name: string) {
    }
}

@EachProperty("services")
@Replaces(ServiceConfig)
export class ExtendedServiceConfig extends ServiceConfig {
    flavour: string | null = null;

    constructor(@Parameter name: string) {
        super(name);
    }
}
''', ["services.one.url": "http://one", "services.one.flavour": "vanilla"])
        def bean = context.getBean(context.classLoader.loadClass("app.ServiceConfig"), Qualifiers.byName("one"))

        expect:
        bean.class.name == "app.ExtendedServiceConfig"
        [bean.name, bean.url, bean.flavour] == ["one", "http://one", "vanilla"]
        context.getBeanDefinition(bean.class).stringValue(ConfigurationReader, "prefix").get() == "services.*"

        cleanup:
        context.close()
    }

    void "a bean for each of another, and for each of those, by their names"() {
        given:
        ApplicationContext context = buildContext('''
import { Context, EachBean, EachProperty, Factory, Parameter, Primary } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";

export abstract class AbstractDataSource {
    abstract kind(): string;
}

@Singleton
@Named("default")
@Primary
export class DefaultDataSource extends AbstractDataSource {
    kind(): string {
        return "default";
    }
}

@EachProperty({ value: "mydatasources", primary: "default" })
export class MyConfiguration {
}

@EachBean(MyConfiguration)
export class MyDataSource extends AbstractDataSource {
    kind(): string {
        return "configured";
    }
}

export class MyHelper {
    help(): string {
        return "help";
    }
}

export class MyBean {
    constructor(private readonly called: string) {
    }

    name(): string {
        return this.called;
    }
}

@Factory
export class MyFactory {
    @EachBean(AbstractDataSource)
    helper(): MyHelper {
        return new MyHelper();
    }

    // created as the application starts, when the name has to be known
    @Context
    @EachBean(MyHelper)
    bean(@Parameter name: string): MyBean {
        return new MyBean(name);
    }
}

@Singleton
export class MyService {
    constructor(@Named("default") private readonly first: MyBean, @Named("foo") private readonly foo: MyBean, @Named("bar") private readonly bar: MyBean) {
    }

    names(): string {
        return [this.first, this.foo, this.bar].map(each => each.name()).join(" ");
    }
}
''', DATA_SOURCES)
        def type = { String name -> context.classLoader.loadClass("app." + name) }
        def byDefault = Qualifiers.byName("default")

        expect:
        getBean(context, "app.MyService").names() == "default foo bar"
        context.getBeansOfType(type("AbstractDataSource"))*.kind().sort() == ["configured", "configured", "configured", "default"]

        and: "one for each, and two of them primary and of the name"
        ["AbstractDataSource", "MyHelper", "MyBean"].each {
            assert context.getBeansOfType(type(it)).size() == 4
            assert context.getBeansOfType(type(it), PrimaryQualifier.INSTANCE).size() == 2
            assert context.getBeansOfType(type(it), byDefault).size() == 2
        }

        when:
        context.getBean(type("AbstractDataSource"), byDefault)

        then:
        thrown(NonUniqueBeanException)

        when:
        context.getBean(type("MyHelper"), byDefault)
        context.getBean(type("MyBean"), byDefault)

        then:
        noExceptionThrown()

        cleanup:
        context.close()
    }

    void "the catalog of the properties says how the names are written"() {
        given:
        String classes = ["Raw", "Normalized", "Generated"].collect {
            '''
@EachProperty({ value: "app.VALUE", catalog: PropertyCatalog.CATALOG })
export class NAME {
    url: string | null = null;

    constructor(@Parameter readonly name: string) {
    }
}
'''.replace("VALUE", it.toLowerCase()).replace("CATALOG", it.toUpperCase()).replace("NAME", it)
        }.join("")
        // a source of its own: the properties of the builder are read as they are written
        propertySource = PropertySource.of(PropertySource.CONTEXT, ["app.raw.Raw_1.url": "url1", "app.raw.Raw_2.url": "url2", "app.normalized.Normalized_1.url": "url1", "app.normalized.Normalized_2.url": "url2",
            "app.default.Default_1.url": "url1", "app.default.Default_2.url": "url2", "app.generated.Generated_1.url": "url1", "app.generated.Generated_2.url": "url2"], SystemPropertiesPropertySource.POSITION + 100)
        ApplicationContext context = buildContext('''
import { EachProperty, Parameter } from "java:io.micronaut.context.annotation";
import { PropertyCatalog } from "java:io.micronaut.core.value";
''' + classes + '''
@EachProperty("app.default")
export class Default {
    url: string | null = null;

    constructor(@Parameter readonly name: string) {
    }
}
''')
        def names = { String type -> context.getBeansOfType(context.classLoader.loadClass("app." + type)).collectEntries { [it.name, it.url] } }

        expect:
        names("Raw") == ["Raw_1": "url1", "Raw_2": "url2"]
        names("Normalized") == ["normalized-1": "url1", "normalized-2": "url2"]
        names("Default") == ["default-1": "url1", "default-2": "url2"]
        names("Generated") == ["generated-1": "url1", "generated-2": "url2"]

        cleanup:
        context.close()
    }

    void "a bean for each that replaces nothing does not replace itself"() {
        given:
        ApplicationContext context = buildContext('''
import { EachBean, EachProperty, Replaces } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@EachProperty({ value: "mydatasources", primary: "default" })
export class MyDataSource {
}

@EachBean(MyDataSource)
@Singleton
@Replaces()
export class MyService {
}
''', DATA_SOURCES)

        expect:
        context.getBeansOfType(context.classLoader.loadClass("app.MyService")).size() == 3

        cleanup:
        context.close()
    }

    void "a prototype interceptor is injected with the qualifier of each bean it introduces"() {
        given:
        ApplicationContext context = buildContext('''
import { Qualifier } from "java:io.micronaut.context";
import { EachBean, EachProperty, Prototype } from "java:io.micronaut.context.annotation";
import { InterceptorBean, Introduction } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Named, Singleton } from "java:jakarta.inject";
import { annotation, provided } from "micronaut";

export const ConnectionAdvice = annotation(Introduction);

@EachProperty({ value: "mydatasources", primary: "default" })
export class MyDataSource {
}

@Prototype
@InterceptorBean(ConnectionAdvice)
export class ConnectionInterceptor implements MethodInterceptor.Required<any, any> {
    constructor(private readonly qualifier: Qualifier<MyDataSource> | null) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        return String(this.qualifier);
    }
}

@EachBean(MyDataSource)
@ConnectionAdvice
export abstract class Connection {
    getCatalog(): string {
        return provided();
    }
}

@Singleton
export class MyBean {
    constructor(@Named("default") private readonly first: Connection, @Named("foo") private readonly foo: Connection, @Named("bar") private readonly bar: Connection) {
    }

    catalogs(): string {
        return [this.first, this.foo, this.bar].map(each => each.getCatalog()).join(" ");
    }
}
''', DATA_SOURCES)

        expect:
        getBean(context, "app.MyBean").catalogs() == "@Named('default') @Named('foo') @Named('bar')"

        cleanup:
        context.close()
    }

    private static final String NULL_RETURN = '''
import { EachBean, Factory, Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { DisabledBeanException } from "java:io.micronaut.context.exceptions";
import { Named, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export class Base {
    constructor(private readonly called: string) {
    }

    name(): string {
        return this.called;
    }
}

export class A extends Base {}
export class B extends Base {}
export class C extends Base {}
export class D extends Base {}
export class D2 extends Base {}
export class D3 extends Base {}
export class D4 extends Base {}
export class E extends Base {}
export class F extends Base {}

@Factory
export class DisablingFactory {
    constructor(private readonly recorder: Recorder) {
    }

    @Prototype
    a(@Parameter name: string): A {
        return null!;
    }

    @Singleton
    @Named("one")
    bOne(): B {
        this.recorder.record("b");
        return new B("one");
    }

    @Singleton
    @Named("two")
    bTwo(): B {
        this.recorder.record("b");
        return new B("two");
    }

    @Singleton
    @Named("three")
    bThree(): B {
        this.recorder.record("b");
        return new B("three");
    }

    @Singleton
    @Named("four")
    bFour(): B {
        this.recorder.record("b");
        throw new DisabledBeanException("four");
    }

    @EachBean(B)
    c(b: B): C {
        this.recorder.record("c");
        if (b.name() === "three") {
            throw new DisabledBeanException("three");
        }
        return new C(b.name());
    }

    @EachBean(C)
    d(c: C): D {
        this.recorder.record("d");
        if (c.name() === "two") {
            throw new DisabledBeanException("two");
        }
        return new D(c.name());
    }

    @EachBean(C)
    d2(c: C | null): D2 {
        this.recorder.record("d2");
        if (c === null || c.name() === "two") {
            throw new DisabledBeanException("none");
        }
        return new D2(c.name());
    }

    @EachBean(C)
    d3(@Parameter c: C): D3 {
        this.recorder.record("d3");
        if (c.name() === "two") {
            throw new DisabledBeanException("two");
        }
        return new D3(c.name());
    }

    @EachBean(C)
    d4(c: C | null): D4 {
        this.recorder.record("d4");
        return new D4("d4");
    }

    @EachBean(D)
    e(d: D, f: F): E {
        return new E("e");
    }

    @Singleton
    f(): F {
        throw new DisabledBeanException("never");
    }
}

@EachBean(D)
export class DProcessor {
    constructor(private readonly d: D) {
    }

    name(): string {
        return this.d.name();
    }
}

@EachBean(D)
export class NullableDProcessor {
    constructor(private readonly d: D | null) {
    }

    name(): string {
        return this.d === null ? "none" : this.d.name();
    }
}

@Singleton
export class NeedsF {
    constructor(private readonly f: F) {
    }
}
'''

    void "a factory method that returns null or throws DisabledBeanException makes no bean of an entry"() {
        given: "one event loop, as each other one calls the methods for objects of its own"
        eventLoops = 1
        ApplicationContext context = buildContext(NULL_RETURN)
        def type = { String name -> context.classLoader.loadClass("app." + name) }
        def names = { String name -> context.getBeansOfType(type(name))*.name().sort() }

        when:
        context.createBean(type("A"), "hello")

        then:
        thrown(BeanContextException)

        expect: "the beans that are left"
        names("B") == ["one", "three", "two"]
        names("C") == ["one", "two"]
        names("D") == ["one"]
        context.getBean(type("D"), Qualifiers.byName("one")).name() == "one"
        names("D2") == ["one"]
        names("D3") == ["one"]
        names("D4") == ["d4"] * 4

        and: "the method is called for each bean there is, and for a missing one where the parameter may be null"
        recorded().count("d") == 2
        recorded().count("d2") == 4
        recorded().count("d3") == 2
        recorded().count("d4") == 4

        and: "a class for each of them"
        names("DProcessor") == ["one"]
        names("NullableDProcessor") == ["none", "none", "none", "one"]
        context.getBean(type("DProcessor"), Qualifiers.byName("one")).name() == "one"

        when: "only the bean it is made for may be missing"
        context.getBean(type("E"), Qualifiers.byName("one"))

        then:
        thrown(NoSuchBeanException)

        when:
        context.getBean(type("F"))

        then:
        thrown(NoSuchBeanException)

        when:
        context.getBean(type("NeedsF"))

        then:
        thrown(DependencyInjectionException)

        cleanup:
        context.close()
    }

    void "nested beans of each are created once, and the disabled ones asked for again"() {
        given: "one event loop, as each other one calls the methods for objects of its own"
        eventLoops = 1
        ApplicationContext context = buildContext(NULL_RETURN)
        def size = { String name -> context.getBeansOfType(context.classLoader.loadClass("app." + name)).size() }

        expect:
        size("D") == 1
        size("C") == 2
        size("B") == 3
        recorded().count("b") == 6
        recorded().count("c") == 4
        recorded().count("d") == 2

        cleanup:
        context.close()
    }

    private static final String COUNTRIES = '''
import { ConfigurationProperties, EachBean, EachProperty, Factory } from "java:io.micronaut.context.annotation";
import { MapFormat } from "java:io.micronaut.core.convert.format";
import { StringConvention } from "java:io.micronaut.core.naming.conventions";
import { PropertyCatalog } from "java:io.micronaut.core.value";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export enum Country {
    FRANCE = "France",
    UAE = "UAE"
}

'''

    private static Map<Object, Object> byName(Map<?, ?> map) {
        return map.collectEntries { key, value -> [key.name(), value] }
    }

    void "a map of beans by the members of an enum is injected, beside a map of values"() {
        given:
        ApplicationContext context = buildContext(COUNTRIES + '''
@EachProperty({ value: "service.countries", catalog: PropertyCatalog.RAW })
export class CountryConfig {
    constructor(readonly population: int, readonly area: int) {
    }
}

@ConfigurationProperties("service")
export class AppConfig {
    constructor(readonly countries: Map<Country, CountryConfig>, @MapFormat({ keyFormat: StringConvention.RAW }) readonly populations: Map<Country, int>) {
    }
}

@EachBean(CountryConfig)
export class CountryClient {
    constructor(private readonly config: CountryConfig) {
    }

    area(): int {
        return this.config.area;
    }
}

@Singleton
export class Reader {
    constructor(private readonly config: AppConfig, private readonly clients: Map<Country, CountryClient>) {
    }

    read(): string {
        return `${this.config.countries.get(Country.FRANCE)?.area} ${this.config.populations.get(Country.UAE)} ${this.clients.get(Country.FRANCE)?.area()} ${this.clients.size}`;
    }
}
''', ["service.countries.France.population": 69081996, "service.countries.France.area": 551695, "service.countries.UAE.population": 11027129, "service.countries.UAE.area": 83600,
      "service.populations.France": 69081996, "service.populations.UAE": 11027129])
        def config = getBean(context, "app.AppConfig")

        expect:
        byName(config.countries).collectEntries { key, value -> [key, [value.population, value.area]] } == [FRANCE: [69081996, 551695], UAE: [11027129, 83600]]
        byName(config.populations) == [FRANCE: 69081996, UAE: 11027129]
        getBean(context, "app.Reader").read() == "551695 11027129 551695 2"

        cleanup:
        context.close()
    }

    void "the map a factory makes comes before one that is collected"() {
        given:
        ApplicationContext context = buildContext(COUNTRIES + '''
@EachProperty({ value: "service.countries", catalog: PropertyCatalog.RAW })
export class CountryConfig {
    constructor(readonly population: int) {
    }
}

export enum Status {
    OPEN = "OPEN",
    CLOSED = "CLOSED"
}

export class Handler {
    constructor(private readonly called: string) {
    }

    handle(): string {
        return this.called;
    }
}

@Factory
export class MapFactory {
    @Singleton
    countries(): Map<Country, CountryConfig> {
        return new Map([[Country.FRANCE, new CountryConfig(99)]]);
    }

    @Singleton
    handlers(): Map<Status, Handler> {
        return new Map([[Status.OPEN, new Handler("open")], [Status.CLOSED, new Handler("closed")]]);
    }
}

@Singleton
export class Reader {
    constructor(private readonly countries: Map<Country, CountryConfig>, private readonly handlers: Map<Status, Handler>) {
    }

    read(): string {
        return `${this.countries.get(Country.FRANCE)?.population} ${this.handlers.get(Status.OPEN)?.handle()} ${this.handlers.size}`;
    }
}
''', ["service.countries.France.population": 1])

        expect:
        getBean(context, "app.Reader").read() == "99 open 2"

        cleanup:
        context.close()
    }

    void "a name that no member of the enum has, and two names of one member, fail the injection"() {
        given:
        ApplicationContext context = buildContext(COUNTRIES + '''
export enum Shard {
    ALPHA = "alpha"OTHER
}

@EachProperty({ value: "shards", catalog: PropertyCatalog.RAW })
export class ShardConfig {
    constructor(readonly size: int) {
    }
}

@Singleton
export class Registry {
    constructor(private readonly shards: Map<Shard, ShardConfig>) {
    }
}
'''.replace("OTHER", other), properties)

        when:
        getBean(context, "app.Registry")

        then:
        def e = thrown(DependencyInjectionException)
        e.message.contains(message)

        cleanup:
        context.close()

        where:
        other              | properties                                            | message
        ', BETA = "beta"'  | ["shards.alpha.size": 10, "shards.typo.size": 20]     | "Cannot convert the name of bean [typo]"
        ""                 | ["shards.alpha.size": 10, "shards.ALPHA.size": 20]    | "More than one bean is named for the key [alpha]"
    }

    void "a map by an enum is not collected of beans a factory method makes for each, where one by name is"() {
        given:
        String source = COUNTRIES + '''
@EachProperty({ value: "shards", catalog: PropertyCatalog.RAW })
export class ShardConfig {
    constructor(readonly size: int) {
    }
}

export class ShardClient {
    constructor(private readonly bytes: int) {
    }

    size(): int {
        return this.bytes;
    }
}

@Factory
export class ShardClientFactory {
    @EachBean(ShardConfig)
    client(config: ShardConfig): ShardClient {
        return new ShardClient(config.size);
    }
}

@Singleton
export class Registry {
    constructor(private readonly clients: Map<KEY, ShardClient>) {
    }

    sizes(): string {
        return [...this.clients].map(([key, client]) => `${key} ${client.size()}`).sort().join(" ");
    }
}
'''
        Map<String, Object> properties = ["shards.France.size": 10, "shards.UAE.size": 20]
        ApplicationContext byName = buildContext(source.replace("KEY", "string"), properties)
        ApplicationContext byEnum = buildContext(source.replace("KEY", "Country"), properties)

        expect:
        getBean(byName, "app.Registry").sizes() == "France 10 UAE 20"

        when:
        getBean(byEnum, "app.Registry")

        then:
        def e = thrown(DependencyInjectionException)
        e.message.contains("java.util.Map<app.Country,app.ShardClient>")

        cleanup:
        byName.close()
        byEnum.close()
    }

    @PendingFeature(reason = "The constructor of a bean with an object on each loop runs when the loop first calls it, after the bean is created")
    void "a constructor that throws DisabledBeanException disables the bean"() {
        given:
        ApplicationContext context = buildContext('''
import { EachBean, EachProperty } from "java:io.micronaut.context.annotation";
import { DisabledBeanException } from "java:io.micronaut.context.exceptions";
import { Parameter } from "java:io.micronaut.context.annotation";

@EachProperty("mydatasources")
export class MyDataSource {
    constructor(@Parameter readonly name: string) {
    }
}

@EachBean(MyDataSource)
export class Processor {
    constructor(private readonly source: MyDataSource) {
        if (source.name === "foo") {
            throw new DisabledBeanException("foo");
        }
    }

    name(): string {
        return this.source.name;
    }
}
''', DATA_SOURCES)

        expect:
        context.getBeansOfType(context.classLoader.loadClass("app.Processor"))*.name().sort() == ["bar", "default"]

        cleanup:
        context.close()
    }
}
