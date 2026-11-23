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
import io.micronaut.context.annotation.ConfigurationReader
import io.micronaut.context.annotation.Property
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.context.visitor.ConfigurationReaderVisitor
import io.micronaut.core.convert.format.ReadableBytes
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ValidatedBeanDefinition
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.validation.visitor.ValidationVisitor
import spock.lang.PendingFeature

import java.time.Duration

/**
 * Classes the configuration is bound to: what the bean definition says of their properties, and what is bound.
 */
class ConfigurationPropertiesSpec extends AbstractTypeScriptTypeElementSpec {

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    // the properties the definition binds, by the methods that set them
    private static Map<String, String> bound(BeanDefinition<?> definition) {
        return definition.injectedMethods.findAll { it.name.startsWith("set") }
            .collectEntries { [it.name, it.annotationMetadata.stringValue(Property, "name").get()] }
    }

    void "the properties of the class and of the classes it extends are bound, under the prefix of each"() {
        given:
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

export class Plain {
    parentTest: string | null = null;
}

@ConfigurationProperties("foo.bar")
export class MyConfig extends Plain {
    host: string | null = null;
    port: int = 8080;
    disableEc2Metadata = "";
    disableEcMetadata = "";
    disableEc2instanceMetadata = "";
    isEnabled = false;
    readonly fixed = "fixed";
    private hidden = "hidden";
    protected internal = "internal";

    setHostAndPort(host: string, port: int): void {
        this.host = host;
        this.port = port;
    }

    read(): string {
        return this.hidden + this.internal;
    }
}

@ConfigurationProperties("baz")
export class ChildConfig extends MyConfig {
    stuff: string | null = null;
}
''')

        expect:
        bound(definitions['$MyConfig$Definition']) == [
            setHost                      : "foo.bar.host",
            setPort                      : "foo.bar.port",
            setDisableEc2Metadata        : "foo.bar.disable-ec2-metadata",
            setDisableEcMetadata         : "foo.bar.disable-ec-metadata",
            setDisableEc2instanceMetadata: "foo.bar.disable-ec2instance-metadata",
            setIsEnabled                 : "foo.bar.is-enabled"]
        definitions['$MyConfig$Definition'].injectedFields.isEmpty()

        and:
        definitions['$ChildConfig$Definition'].stringValue(ConfigurationReader, "prefix").get() == "foo.bar.baz"
        bound(definitions['$ChildConfig$Definition']).setStuff == "foo.bar.baz.stuff"
        bound(definitions['$ChildConfig$Definition']).setHost == "foo.bar.host"
        bound(definitions['$ChildConfig$Definition']).size() == 7
    }

    @PendingFeature(reason = "The properties of a class that is not data itself are left out of the data class that extends it")
    void "the properties of a class that is not bound itself are bound with those of a class that extends it"() {
        given:
        ApplicationContext context = buildContext('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

export class Plain {
    parentTest: string | null = null;
}

@ConfigurationProperties("foo")
export class MyConfig extends Plain {
    host: string | null = null;
}
''', ["foo.host": "h", "foo.parent-test": "p"])
        def bean = getBean(context, "app.MyConfig")

        expect:
        bean.host == "h"
        bean.parentTest == "p"

        cleanup:
        context.close()
    }

    void "includes and excludes: #members"() {
        expect:
        bound(buildBeanDefinition("app", "MyProperties", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Parent {
    parentPublic: string | null = null;
    anotherParentPublic: string | null = null;
}

@ConfigurationProperties({ value: "foo", MEMBERS })
export class MyProperties extends Parent {
    ownPublic: string | null = null;
    anotherPublic: string | null = null;
}
'''.replace("MEMBERS", members))).keySet() == ["setParentPublic", "setOwnPublic"] as Set

        where:
        members << ['includes: ["ownPublic", "parentPublic"]', 'excludes: ["anotherPublic", "anotherParentPublic"]']
    }

    void "values are converted as their type and their annotations say, and a Set is one"() {
        given:
        ApplicationContext context = buildContext('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { MapFormat, ReadableBytes } from "java:io.micronaut.core.convert.format";
import { StringConvention } from "java:io.micronaut.core.naming.conventions";
import { PostConstruct } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { URI } from "java:java.net";
import { Duration } from "java:java.time";
import type { int, long } from "micronaut";

export enum Foo {
    BAR = "BAR",
    BAZ = "BAZ"
}

@ConfigurationProperties("more.stuff")
export class MyConfig {
    foos: Set<Foo> = new Set();
    names: ReadonlySet<string> | null = null;
    lists: Record<string, Set<string>> | null = null;
    @ReadableBytes
    size: long = 1;
    timeout: Duration | null = null;
    uris: URI[] = [];
    @MapFormat({ keyFormat: StringConvention.UNDER_SCORE_SEPARATED_LOWER_CASE })
    settings: Record<string, string> | null = null;
    initialized = "no";

    @PostConstruct
    init(): void {
        this.initialized = "yes";
    }
}

@Singleton
export class Reader {
    constructor(private readonly config: MyConfig) {
    }

    read(): string {
        const config = this.config;
        return `${config.foos.has(Foo.BAR)} ${config.foos.size} ${config.names?.has("a")} ${config.lists?.["one"]?.has("x")} ${config.settings?.["url_escaping_charset"]}`;
    }

    take(foos: Set<Foo>, names: Set<string>): boolean {
        return foos.has(Foo.BAZ) && names.has("a") && !names.has("b");
    }

    give(): Set<Foo> {
        return new Set([Foo.BAR]);
    }
}
''', ["more.stuff.foos": ["BAR"], "more.stuff.names": ["a", "b"], "more.stuff.lists.one": ["x"], "more.stuff.size": "10MB", "more.stuff.timeout": "2s", "more.stuff.uris": "http://localhost:9999",
      "more.stuff.settings.urlEscapingCharset": "UTF-8"])
        def config = getBean(context, "app.MyConfig")
        def reader = getBean(context, "app.Reader")

        expect:
        config.foos*.name() == ["BAR"]
        config.foos instanceof Set
        config.size == 10 * 1024 * 1024
        config.timeout == Duration.ofSeconds(2)
        config.uris == [URI.create("http://localhost:9999")]
        config.settings == [url_escaping_charset: "UTF-8"]
        context.getBeanDefinition(config.class).injectedMethods.find { it.name == "setSize" }.arguments[0].annotationMetadata.hasAnnotation(ReadableBytes)

        and: "a Set of Java is a Set of JavaScript, in an object and as a parameter"
        reader.read() == "true 1 true true UTF-8"
        reader.take(EnumSet.of(config.foos[0].class.enumConstants[1]), ["a"] as Set)
        reader.give()*.name() == ["BAR"]

        and:
        config.initialized == "yes"

        cleanup:
        context.close()
    }

    void "the constructor of a class has the properties as arguments, each with its constraints"() {
        given:
        visitors = [new ValidationVisitor(), new ConfigurationReaderVisitor()]
        String source = '''
import { ConfigurationProperties, EachProperty } from "java:io.micronaut.context.annotation";
import { NotBlank } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@ConfigurationProperties("foo.bar")
export class MyConfig {
    constructor(@NotBlank readonly host: string, readonly serverPort: int) {
    }
}

@ConfigurationProperties("foo.bar.baz")
export class ChildConfig {
    constructor(readonly stuff: string) {
    }
}

@EachProperty("each")
export class Each {
    constructor(@NotBlank readonly host: string, readonly serverPort: int) {
    }
}
'''
        def names = { BeanDefinition<?> definition -> definition.constructor.arguments*.annotationMetadata*.stringValue(Property, "name")*.get() }
        ApplicationContext context = buildContext(source, ["foo.bar.host": "test", "foo.bar.server-port": "9999", "foo.bar.baz.stuff": "stuff", "each.one.host": "one", "each.one.server-port": 1])
        def config = getBean(context, "app.MyConfig")
        def each = getBean(context, "app.Each")

        expect:
        names(getBeanDefinition(context, "app.MyConfig")) == ["foo.bar.host", "foo.bar.server-port"]
        getBeanDefinition(context, "app.MyConfig") instanceof ValidatedBeanDefinition
        names(getBeanDefinition(context, "app.ChildConfig")) == ["foo.bar.baz.stuff"]
        names(getBeanDefinition(context, "app.Each")) == ["each.*.host", "each.*.server-port"]

        and:
        [config.host, config.serverPort] == ["test", 9999]
        getBean(context, "app.ChildConfig").stuff == "stuff"
        [each.host, each.serverPort] == ["one", 1]

        cleanup:
        context.close()
    }

    void "the constructor takes other configuration, and a bean is refused there"() {
        given:
        String source = '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@ConfigurationProperties("xyz")
export class OtherConfig {
    name: string | null = null;
}

@ConfigurationProperties("abc")
export class MissingConfig {
    name: string | null = null;
}

@Singleton
export class OtherSingleton {
    hello(): string {
        return "hello";
    }
}

@ConfigurationProperties("foo.bar")
export class MyConfig {
    constructor(readonly host: string, readonly serverPort: int, readonly otherConfig: OtherConfig, readonly missing: MissingConfigBEAN) {
    }
}

@Singleton
export class Reader {
    constructor(private readonly config: MyConfig) {
    }

    read(): string {
        return `${this.config.host} ${this.config.serverPort} ${this.config.otherConfig.name} ${this.config.missing.name}`;
    }
}
'''
        ApplicationContext context = buildContext(source.replace("BEAN", ""), ["foo.bar.host": "test", "foo.bar.server-port": "123", "xyz.name": "33"])

        expect:
        getBean(context, "app.Reader").read() == "test 123 33 null"

        and: "an object of the class is copied, which a bean is not"
        buildErrors("app", source.replace("BEAN", ", readonly other: OtherSingleton")).any {
            it.contains("The objects of [app.MyConfig] are data") && it.contains("but the property [other] holds an object of a class that is not data, which cannot be copied")
        }
        buildErrors("app", source.replace("BEAN", ", other: OtherSingleton")).any { it.contains("but the parameter [other] of its constructor is not a property of the class") }

        cleanup:
        context.close()
    }

    void "a class that a factory makes is bound, and keeps what the factory gave it where nothing is configured"() {
        given:
        ApplicationContext context = buildContext('''
import { ConfigurationProperties, Factory, Replaces } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@ConfigurationProperties("test.config")
export class MyConfig {
    host: string | null = null;
    port: int = 1;
}

export class Plain {
    constructor(private readonly host: string) {
    }

    read(): string {
        return this.host;
    }
}

@Factory
export class MyFactory {
    @Singleton
    @Replaces(MyConfig)
    myConfig(): MyConfig {
        const config = new MyConfig();
        config.host = "from-factory";
        config.port = 9999;
        return config;
    }

    @Singleton
    plain(): Plain {
        return new Plain("from-factory");
    }
}

@Singleton
export class Reader {
    constructor(private readonly config: MyConfig) {
    }

    read(): string {
        return `${this.config.host} ${this.config.port}`;
    }
}
''', ["test.config.host": "from-config", "plain.host": "from-config"])
        def config = getBean(context, "app.MyConfig")

        expect:
        [config.host, config.port] == ["from-config", 9999]
        getBean(context, "app.Reader").read() == "from-config 9999"

        and: "a class without the annotation is left as the factory made it"
        getBean(context, "app.Plain").read() == "from-factory"

        cleanup:
        context.close()
    }

    void "a configuration that breaks its constraints fails the bean"() {
        given:
        ApplicationContext context = buildContext('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Valid } from "java:jakarta.validation";
import { NotBlank, NotNull } from "java:jakarta.validation.constraints";
import { URL } from "java:java.net";

@ConfigurationProperties("foo.bar")
export class ValidatedConfig {
    @NotNull
    url: URL | null = null;

    @NotBlank
    name: string | null = null;
}

@Introspected
export class Pojo {
    @NotBlank
    name = "";
}

@ConfigurationProperties("test.valid")
export class WithValid {
    @Valid
    pojos: Pojo[] = [];
}
''', properties, true)
        CompiledIntrospections.register(context)
        def type = context.classLoader.loadClass("app.ValidatedConfig")
        String failure = null
        def config = null
        try {
            config = context.getBean(type)
        } catch (BeanInstantiationException e) {
            failure = e.message
        }

        expect:
        context.getBeanDefinition(type) instanceof ValidatedBeanDefinition
        context.getBeanDefinition(context.classLoader.loadClass("app.WithValid")) instanceof ValidatedBeanDefinition
        config?.url == url
        config?.name == name
        failure?.contains("url - must not be null") == invalid
        failure?.contains("name - must not be blank") == invalid

        cleanup:
        context.close()

        where:
        properties                                                                                        | invalid | url                         | name
        ["micronaut.server.port": -1]                                                                     | true    | null                        | null
        ["micronaut.server.port": -1, "foo.bar.url": "http://localhost", "foo.bar.name": "test"]          | null    | new URL("http://localhost") | "test"
    }

    void "a prefix that another annotation gives: #reader"() {
        expect:
        bound(buildBeanDefinition("app", "MyBean", '''
import { AliasFor, ConfigurationReader } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

@Singleton
@ConfigurationReader({ READER: "endpoints" })
class EndpointMembers {
    @AliasFor({ annotation: ConfigurationReader, member: MEMBER })
    @AliasFor({ member: "id" })
    value?: string;

    @AliasFor({ member: "value" })
    @AliasFor({ annotation: ConfigurationReader, member: MEMBER })
    id?: string;
}
export const Endpoint = annotation(EndpointMembers);

@Endpoint("simple")
export class MyBean {
    myValue: string | null = null;
}
'''.replace("READER", reader).replace("MEMBER", member))) == [setMyValue: path]

        where:
        reader       | member     | path
        "prefix"     | '"value"'  | "simple.my-value"
        "prefix"     | '"prefix"' | "simple.my-value"
        "basePrefix" | '"value"'  | "endpoints.simple.my-value"
        "basePrefix" | '"prefix"' | "endpoints.simple.my-value"
    }

    void "a list of configurations is bound to the getters of an abstract class"() {
        given:
        ApplicationContext context = buildContext('''
import { EachProperty } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@EachProperty({ value: "parent.children", list: true })
export abstract class Child {
    abstract getPropA(): string;
    abstract getPropB(): string;
}

@Singleton
export class Reader {
    constructor(private readonly children: Child[]) {
    }

    read(): string {
        return this.children.map(child => child.getPropA() + child.getPropB()).sort().join(" ");
    }
}
''', ["parent.children": [["prop-a": "a1", "prop-b": "b1"], ["prop-a": "a2", "prop-b": "b2"]], "micronaut.server.port": -1], true)
        def definition = context.getBeanDefinitions(context.classLoader.loadClass("app.Child")).first()

        expect:
        definition.stringValue(ConfigurationReader, "prefix").get() == "parent.children[*]"
        definition.getRequiredMethod("getPropA").stringValue(Property, "name").get() == "parent.children[*].prop-a"
        getBean(context, "app.Reader").read() == "a1b1 a2b2"

        cleanup:
        context.close()
    }
}
