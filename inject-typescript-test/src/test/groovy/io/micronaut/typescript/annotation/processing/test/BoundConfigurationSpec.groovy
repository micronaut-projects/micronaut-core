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
import io.micronaut.core.util.Toggleable
import io.micronaut.inject.ValidatedBeanDefinition
import io.micronaut.inject.qualifiers.Qualifiers

/**
 * Classes the configuration is bound to, once or once for each name, and the beans made of them.
 */
class BoundConfigurationSpec extends AbstractTypeScriptTypeElementSpec {

    void "a configuration class with constraints is validated and injected"() {
        given:
        String source = '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { NotBlank } from "java:jakarta.validation.constraints";

@ConfigurationProperties("service")
export class ServiceConfig {
    @NotBlank
    name!: string;
}

@Singleton
export class Service {
    @Inject
    private injected!: ServiceConfig;

    constructor(private readonly config: ServiceConfig) {
    }

    names(): string {
        return `${this.config.name} ${this.injected.name}`;
    }
}
'''
        ApplicationContext context = buildContext(source, ["service.name": "catalog"])

        expect:
        buildBeanDefinition("app", "ServiceConfig", source) instanceof ValidatedBeanDefinition
        getBean(context, "app.Service").names() == "catalog catalog"

        cleanup:
        context.close()
    }

    void "one object for each name, as a Java interface, and the beans a class and a factory make of each"() {
        given:
        ApplicationContext context = buildContext('''
import { EachBean, EachProperty, Factory, Parameter, Replaces } from "java:io.micronaut.context.annotation";
import { Toggleable } from "java:io.micronaut.core.util";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@EachProperty("engines")
export class EngineConfiguration implements Toggleable.Required {
    cylinders!: int;
    enabled: boolean = true;

    isEnabled(): boolean {
        return this.enabled;
    }
}

@EachBean(EngineConfiguration)
export class Engine {
    constructor(private readonly config: EngineConfiguration, @Parameter private readonly name: string) {
    }

    describe(): string {
        return `${this.name} ${this.config.cylinders} ${this.config.enabled}`;
    }
}

export class Gearbox {
    constructor(private readonly config: EngineConfiguration) {
    }

    cylinders(): int {
        return this.config.cylinders;
    }
}

@Factory
export class Gearboxes {
    @EachBean(EngineConfiguration)
    gearbox(config: EngineConfiguration): Gearbox {
        return new Gearbox(config);
    }
}

@EachProperty({ value: "sources", primary: "default" })
export class Source {
    xyz!: string;
}

@EachBean(Source)
@Singleton
@Replaces()
export class Service {
    constructor(readonly source: Source) {
    }
}
''', ["engines.ferrari.cylinders": "8", "engines.ferrari.enabled": false, "engines.ford.cylinders": "6",
      "sources.default.xyz": "111", "sources.foo.xyz": "111", "sources.bar.xyz": "111"])
        def named = { String type, String name -> getBean(context, "app." + type, Qualifiers.byName(name)) }

        expect: "the configuration of each name"
        named("EngineConfiguration", "ferrari").cylinders == 8
        !((Toggleable) named("EngineConfiguration", "ferrari")).enabled
        named("EngineConfiguration", "ford").cylinders == 6
        ((Toggleable) named("EngineConfiguration", "ford")).enabled

        and: "a bean of a class for each, with its name"
        named("Engine", "ferrari").describe() == "ferrari 8 false"
        named("Engine", "ford").describe() == "ford 6 true"

        and: "a bean a factory makes for each"
        named("Gearbox", "ferrari").cylinders() == 8
        named("Gearbox", "ford").cylinders() == 6

        and: "a bean for each that replaces nothing does not replace itself"
        context.getBeansOfType(context.classLoader.loadClass("app.Service")).size() == 3

        cleanup:
        context.close()
    }

    void "the names of properties, the ones that are included, and how the keys of a map are kept"() {
        given:
        java('''
package endpoints;

import io.micronaut.context.annotation.AliasFor;
import io.micronaut.context.annotation.ConfigurationReader;
import jakarta.inject.Singleton;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Singleton
@ConfigurationReader(prefix = "endpoints")
public @interface SimpleEndpoint {
    @AliasFor(annotation = ConfigurationReader.class, member = ConfigurationReader.PREFIX)
    @AliasFor(member = "id")
    String value() default "";

    @AliasFor(member = "value")
    @AliasFor(annotation = ConfigurationReader.class, member = ConfigurationReader.PREFIX)
    String id() default "";
}
''', '''
package endpoints;

import io.micronaut.context.annotation.AliasFor;
import io.micronaut.context.annotation.ConfigurationReader;
import jakarta.inject.Singleton;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Singleton
@ConfigurationReader(basePrefix = "endpoints")
public @interface BaseEndpoint {
    @AliasFor(annotation = ConfigurationReader.class, member = ConfigurationReader.PREFIX)
    @AliasFor(member = "id")
    String value() default "";

    @AliasFor(member = "value")
    @AliasFor(annotation = ConfigurationReader.class, member = ConfigurationReader.PREFIX)
    String id() default "";
}
''')
        ApplicationContext context = buildContext('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { MapFormat } from "java:io.micronaut.core.convert.format";
import { StringConvention } from "java:io.micronaut.core.naming.conventions";
import { PostConstruct } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { BaseEndpoint, SimpleEndpoint } from "java:endpoints";

@ConfigurationProperties("aws")
export class Aws {
    disableEc2Metadata!: string;
    disableEcMetadata!: string;
    disableEc2instanceMetadata!: string;
}

@ConfigurationProperties({ value: "include", includes: ["publicField"] })
export class Included {
    publicField: string = "default";
    anotherPublicField: string = "default";
}

@ConfigurationProperties({ value: "exclude", excludes: ["anotherPublicField"] })
export class Excluded {
    publicField: string = "default";
    anotherPublicField: string = "default";
}

@SimpleEndpoint("simple")
export class Simple {
    myValue: string | null = null;
}

@BaseEndpoint("simple")
export class Base {
    myValue: string | null = null;
}

@ConfigurationProperties("entity")
export class Entity {
    prop!: string;
    initialized: string | null = null;

    @PostConstruct
    init(): void {
        this.initialized = this.prop;
    }
}

@Singleton
export class Reader {
}

@ConfigurationProperties("conf")
export class Animals {
    @MapFormat({ keyFormat: StringConvention.RAW })
    animals: Map<string, string> = new Map();
}
''', ["aws.disable-ec2-metadata": "disabled", "aws.disable-ec-metadata": "enabled", "aws.disable-ec2instance-metadata": "instance-disabled",
      "include.public-field": "configured", "include.another-public-field": "ignored",
      "exclude.public-field": "configured", "exclude.another-public-field": "ignored",
      "simple.my-value": "simple-value", "endpoints.simple.my-value": "base-value",
      "entity.prop": "configured", "conf.animals.VERY_FAST": "rabbit"])
        def aws = getBean(context, "app.Aws")

        expect: "a property with a digit in its name"
        aws.disableEc2Metadata == "disabled"
        aws.disableEcMetadata == "enabled"
        aws.disableEc2instanceMetadata == "instance-disabled"

        and: "a property that is left out keeps what the class wrote"
        getBean(context, "app.Included").publicField == "configured"
        getBean(context, "app.Included").anotherPublicField == "default"
        getBean(context, "app.Excluded").publicField == "configured"
        getBean(context, "app.Excluded").anotherPublicField == "default"

        and: "the prefix a Java annotation gives by an alias"
        getBean(context, "app.Simple").myValue == "simple-value"
        getBean(context, "app.Base").myValue == "base-value"

        and: "the method that runs after the configuration is bound"
        getBean(context, "app.Entity").prop == "configured"
        getBean(context, "app.Entity").initialized == "configured"

        and: "the keys of a map as they are written"
        getBean(context, "app.Animals").animals == [VERY_FAST: "rabbit"]

        cleanup:
        context.close()
    }

    void "a constructor is given the configuration, another configuration class and a bean"() {
        given:
        String source = '''
import { ConfigurationInject, ConfigurationProperties, EachProperty } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@ConfigurationProperties("xyz")
export class OtherConfig {
    name!: string;
}

@Singleton
export class OtherSingleton {
    say(): string {
        return "bean";
    }
}

@ConfigurationProperties("foo.bar")
export class ConfigWithConstructor {
    constructor(readonly host: string, readonly serverPort: int, readonly otherConfig: OtherConfig) {
    }
}

@EachProperty("engines")
export class EngineConfiguration {
    constructor(readonly cylinders: int, readonly manufacturer: string) {
    }
}

@ConfigurationProperties("foo.bar")
export class ConfigWithMethod {
    host = "";
    serverPort: int = 0;
    other = "";

    @ConfigurationInject
    inject(host: string, serverPort: int, otherConfig: OtherConfig, otherSingleton: OtherSingleton): void {
        this.host = host;
        this.serverPort = serverPort;
        this.other = `${otherConfig.name} ${otherSingleton.say()}`;
    }
}
'''
        ApplicationContext context = buildContext(source, ["foo.bar.host": "test", "foo.bar.server-port": "123", "xyz.name": "other",
            "engines.ferrari.cylinders": "8", "engines.ferrari.manufacturer": "Ferrari", "engines.ford.cylinders": "6", "engines.ford.manufacturer": "Ford"])
        def config = getBean(context, "app.ConfigWithConstructor")
        def arguments = { String name -> buildBeanDefinition("app", name, source).constructor.arguments }
        def engine = { String name -> getBean(context, "app.EngineConfiguration", Qualifiers.byName(name)) }

        expect:
        config.host == "test"
        config.serverPort == 123
        config.otherConfig.name == "other"
        arguments("ConfigWithConstructor")[0].synthesize(Property).name() == "foo.bar.host"
        arguments("ConfigWithConstructor")[1].synthesize(Property).name() == "foo.bar.server-port"
        arguments("EngineConfiguration")[0].synthesize(Property).name() == "engines.*.cylinders"
        arguments("EngineConfiguration")[1].synthesize(Property).name() == "engines.*.manufacturer"
        engine("ferrari").cylinders == 8
        engine("ferrari").manufacturer == "Ferrari"
        engine("ford").cylinders == 6
        engine("ford").manufacturer == "Ford"

        and: "a method that is given the configuration and beans"
        getBean(context, "app.ConfigWithMethod").host == "test"
        getBean(context, "app.ConfigWithMethod").serverPort == 123
        getBean(context, "app.ConfigWithMethod").other == "other bean"

        cleanup:
        context.close()
    }

    void "a configuration inside another is a class of its own with the whole prefix"() {
        given:
        ApplicationContext context = buildContext('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

@ConfigurationProperties("test.inner.nested")
export class ThirdLevel {
    num: int = 0;
}

@ConfigurationProperties("test.inner")
export class Inner {
    foo = "";

    constructor(readonly thirdLevel: ThirdLevel) {
    }
}

@ConfigurationProperties("test")
export class Outer {
    name = "";
    age: int = 0;

    constructor(readonly inner: Inner) {
    }
}
''', ["test.name": "test1", "test.age": "10", "test.inner.foo": "test2", "test.inner.nested.num": "20"])
        def outer = getBean(context, "app.Outer")

        expect:
        outer.name == "test1"
        outer.age == 10
        outer.inner.foo == "test2"
        outer.inner.thirdLevel.num == 20
        getBeanDefinition(context, "app.ThirdLevel").synthesize(ConfigurationReader).prefix() == "test.inner.nested"

        cleanup:
        context.close()
    }
}
