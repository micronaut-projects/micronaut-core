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
import io.micronaut.context.condition.OperatingSystem
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.inject.BeanDefinition
import spock.lang.PendingFeature

/**
 * The requirements of a bean written in TypeScript.
 */
class RequiresSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String BEAN = '''
import { Requirements, Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { AtomicInteger } from "java:java.util.concurrent.atomic";
import { String } from "java:java.lang";
import { annotation } from "micronaut";

export const MetaRequires = annotation(Requires({ property: "foo.bar", value: "test" }), Requires({ beans: String }));

@Singleton
DECORATOR
export class MyBean {
}
'''

    private boolean enabled(BeanDefinition<?> definition, Map<String, Object> given) {
        def builder = ApplicationContext.builder((given.env ?: []) as String[]).properties((Map<String, Object>) given.config ?: [:]).beanDefinitionsProvider { getBuiltInBeanReferences() }
        OperatingSystem.instance = given.os == null ? null : new OperatingSystem((Requires.Family) given.os)
        ApplicationContext context = builder.build().start()
        try {
            if (given.bean != null) {
                context.registerSingleton(given.bean)
            }
            return definition.isEnabled(context)
        } finally {
            context.close()
            OperatingSystem.instance = null
        }
    }

    void "#decorator"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "MyBean", BEAN.replace("DECORATOR", decorator))

        expect:
        met.findAll { !enabled(definition, it) } == []
        unmet.findAll { enabled(definition, it) } == []

        where:
        decorator                                                               | met                                                                            | unmet
        '@Requires({ property: "foo.bar" })'                                    | [[config: ["foo.bar": true]]]                                              | [[:]]
        '@Requires({ property: "foo.bar", value: "test" })'                     | [[config: ["foo.bar": "test"]]]                                            | [[:], [config: ["foo.bar": "blah"]]]
        '@Requires({ property: "foo.bar", notEquals: "bar" })'                  | [[:], [config: ["foo.bar": "test"]]]                                       | [[config: ["foo.bar": "bar"]]]
        '@Requires({ property: "foo.bar", pattern: "\\\\d+" })'                 | [[config: ["foo.bar": "10"]]]                                              | [[:], [config: ["foo.bar": "blah"]]]
        '@Requires({ missingProperty: "foo.bar" })'                             | [[:]]                                                                          | [[config: ["foo.bar": true]]]
        '@Requires({ beans: String })'                                          | [[bean: "foo"]]                                                                | [[:]]
        '@Requires({ beans: [String] })'                                        | [[bean: "foo"]]                                                                | [[:]]
        '@Requires({ missingBeans: String })'                                   | [[:]]                                                                          | [[bean: "foo"]]
        '@Requires({ classes: AtomicInteger })'                                 | [[:]]                                                                          | []
        '@Requires({ missing: AtomicInteger })'                                 | []                                                                             | [[:]]
        '@Requires({ missingClasses: "java.lang.String" })'                     | []                                                                             | [[:]]
        '@Requires({ missingClasses: ["example.DoesNotExist"] })'               | [[:]]                                                                          | []
        '@Requires({ env: "foo" })'                                             | [[env: ["foo"]]]                                                               | [[:]]
        '@Requires({ notEnv: "foo" })'                                          | [[:]]                                                                          | [[env: ["foo"]]]
        '@Requires({ notEnv: ["foo", "bar"] })'                                 | [[:]]                                                                          | [[env: ["foo"]], [env: ["bar"]]]
        '@Requires({ sdk: Requires.Sdk.JAVA, value: "8" })'                     | [[:]]                                                                          | []
        '@Requires({ sdk: Requires.Sdk.JAVA, version: "800" })'                 | []                                                                             | [[:]]
        '@Requires({ os: [Requires.Family.WINDOWS, Requires.Family.MAC_OS] })'  | [[os: Requires.Family.WINDOWS]]                                                | [[os: Requires.Family.LINUX]]
        '@Requires({ notOs: [Requires.Family.WINDOWS, Requires.Family.MAC_OS] })' | [[os: Requires.Family.LINUX]]                                                | [[os: Requires.Family.WINDOWS]]
        '@MetaRequires'                                                         | [[config: ["foo.bar": "test"], bean: "foo"]]                               | [[:], [bean: "foo"], [config: ["foo.bar": "test"]]]
        '@Requires({ property: "a" }) @Requires({ property: "b" })'             | [[config: ["a": 1, "b": 2]]]                                               | [[config: ["a": 1]], [config: ["b": 1]]]
        '@Requirements([Requires({ property: "a" }), Requires({ property: "b" })])' | [[config: ["a": 1, "b": 2]]]                                           | [[config: ["a": 1]]]
    }

    void "a type that another declares is required"() {
        given:
        java('''
package beside;

public class Outer {
    public static class Inner {
    }
}
''')
        def definition = buildBeanDefinition("app", "MyBean", '''
import { Outer } from "java:beside";
import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
@Requires({ beans: Outer.Inner })
export class MyBean {
}
''')

        expect:
        enabled(definition, [bean: definition.class.classLoader.loadClass('beside.Outer$Inner').newInstance()])
        !enabled(definition, [:])
    }

    private static List<String> missing(ApplicationContext context, String type) {
        try {
            context.getBean(context.classLoader.loadClass(type))
            return []
        } catch (NoSuchBeanException e) {
            return e.message.readLines()
        }
    }

    void "the message of a missing bean says what its requirements are, and those of what it is made for"() {
        given:
        ApplicationContext context = buildContext('''
import { ConfigurationProperties, EachBean, EachProperty, Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
@Requires({ property: "foo", value: "bar" })
export class Valued {
}

@Singleton
@Requires({ sdk: Requires.Sdk.JAVA, version: "800" })
export class Versioned {
}

@Requires({ property: "myconf" })
@ConfigurationProperties("myconf")
export class MyConfiguration {
}

@EachBean(MyConfiguration)
export class MyClient {
}

@EachBean(MyClient)
export class MyBean {
}

@Requires({ property: "myconf.helper", pattern: "abc" })
@Singleton
export class MyHelper {
}

export interface Multiple {
    multiple(): string;
}

@Requires({ property: "myconf" })
@Requires({ missingProperty: "myconf2.multiple" })
@ConfigurationProperties("myconf")
export class MyDefaultConfiguration implements Multiple {
    multiple(): string {
        return "no";
    }
}

@Requires({ bean: MyHelper })
@EachProperty({ value: "myconf2.multiple", primary: "default" })
export class MyMultiConfiguration implements Multiple {
    multiple(): string {
        return "yes";
    }
}

@EachBean(Multiple)
export class MultipleClient {
}

@EachBean(MultipleClient)
export class MultipleBean {
}
''')

        expect:
        missing(context, "app.Valued") == ["No bean of type [app.Valued] exists. ", "* [Valued] is disabled because:", " - Required property [foo] with value [bar] not present"]
        missing(context, "app.Versioned") == ["No bean of type [app.Versioned] exists. ", "* [Versioned] is disabled because:",
            " - Java major version [${Runtime.version().feature()}] must be at least 800".toString()]

        and:
        missing(context, "app.MyBean") == [
            "No bean of type [app.MyBean] exists. ",
            "* [MyBean] requires the presence of a bean of type [app.MyClient].",
            " * [MyClient] requires the presence of a bean of type [app.MyConfiguration].",
            "  * [MyConfiguration] is disabled because:",
            "   - Required property [myconf] not present"]

        and:
        missing(context, "app.MultipleBean") == [
            "No bean of type [app.MultipleBean] exists. ",
            "* [MultipleBean] requires the presence of a bean of type [app.MultipleClient].",
            " * [MultipleClient] requires the presence of a bean of type [app.Multiple].",
            "  * [MyDefaultConfiguration] a candidate of [Multiple] is disabled because:",
            "   - Required property [myconf] not present",
            "  * [MyMultiConfiguration] a candidate of [Multiple] is disabled because:",
            "   - No bean of type [app.MyHelper] present within context",
            "   * [MyHelper] is disabled because:",
            "    - Required property [myconf.helper] not present"]

        cleanup:
        context.close()
    }

    private static final String CONFIGURATION = '''
import { ConfigurationProperties, Factory, Property, Requires } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@ConfigurationProperties("outer")
export class SimpleConfig {
    outerProperty: string | null = null;
    simpleConfigProperty: string | null = null;
}

@ConfigurationProperties("inherited")
export class InheritedConfig extends SimpleConfig {
    inheritedProperty: string | null = null;
}

@ConfigurationProperties("type")
export class TypesConfig {
    stringProperty: string | null = null;
    boolProperty: boolean | null = null;
    intProperty: int | null = null;
}

@ConfigurationProperties("record")
export class RecordConfig {
    constructor(readonly num: int, readonly name: string) {
    }
}

@ConfigurationProperties("primitive")
export class PrimitiveConfig {
    intProperty: int = 0;
    boolProperty = false;
}

@Singleton
DECORATORS
export class MyBean {
}

export class Product {
    name(): string {
        return "product";
    }
}

@Factory
export class ProductFactory {
    @Singleton
    DECORATORS
    product(): Product {
        return new Product();
    }
}
'''

    void "a property of a bean: #decorators"() {
        given:
        ApplicationContext context = buildContext(CONFIGURATION.replace("DECORATORS", decorators), properties)

        expect: "for a class, and for what a factory makes"
        missing(context, "app.MyBean").empty == met
        missing(context, "app.Product").empty == met

        cleanup:
        context.close()

        where:
        decorators                                                                                                                                                                         | properties                                                                                     | met
        '@Requires({ bean: SimpleConfig, beanProperty: "outerProperty" })'                                                                                                                 | ["outer.outer-property": "anyValue"]                                                           | true
        '@Requires({ bean: SimpleConfig, beanProperty: "outerProperty" })'                                                                                                                 | [:]                                                                                            | false
        '@Requires({ bean: SimpleConfig, beanProperty: "outerProperty", notEquals: "concrete" })'                                                                                          | [:]                                                                                            | true
        '@Requires({ bean: SimpleConfig, beanProperty: "outerProperty", notEquals: "concrete" })'                                                                                          | ["outer.outer-property": "concrete"]                                                           | false
        '@Requires({ bean: InheritedConfig, beanProperty: "inheritedProperty", value: "v" }) @Requires({ bean: TypesConfig, beanProperty: "intProperty", value: "1" })'                    | ["outer.inherited.inherited-property": "v", "type.int-property": "1"]                          | true
        '@Requires({ bean: InheritedConfig, beanProperty: "inheritedProperty", value: "v" }) @Requires({ bean: TypesConfig, beanProperty: "intProperty", value: "1" })'                    | ["outer.inherited.inherited-property": "v"]                                                    | false
        '@Requires({ bean: InheritedConfig, beanProperty: "inheritedProperty" })'                                                                                                          | ["inherited.inherited-property": "v"]                                                          | false
        '@Requires({ bean: InheritedConfig, beanProperty: "outerProperty" })'                                                                                                              | ["outer.outer-property": "v"]                                                                  | true
        '@Requires({ bean: TypesConfig, beanProperty: "boolProperty", value: "true" }) @Requires({ bean: TypesConfig, beanProperty: "stringProperty", notEquals: "disabled" })'            | ["type.bool-property": true, "type.string-property": "test"]                                   | true
        '@Requires({ bean: TypesConfig, beanProperty: "boolProperty", value: "true" }) @Requires({ bean: TypesConfig, beanProperty: "stringProperty", notEquals: "disabled" })'            | ["type.bool-property": true, "type.string-property": "disabled"]                               | false
        '@Requires({ bean: RecordConfig, beanProperty: "name", notEquals: "other" }) @Requires({ bean: RecordConfig, beanProperty: "num", value: "10" })'                                  | ["record.num": 10, "record.name": "test"]                                                      | true
        '@Requires({ bean: PrimitiveConfig, beanProperty: "intProperty", value: "0" }) @Requires({ bean: PrimitiveConfig, beanProperty: "boolProperty", value: "false" })'                 | [:]                                                                                            | true
        '@Requires({ bean: PrimitiveConfig, beanProperty: "intProperty", value: "0" }) @Requires({ bean: PrimitiveConfig, beanProperty: "boolProperty", value: "false" })'                 | ["primitive.int-property": 1]                                                                  | false
    }

    void "the definition of what a factory makes keeps each requirement"() {
        given:
        def definition = buildBeanDefinitions("app", CONFIGURATION.replace("DECORATORS", '@Requires({ bean: PrimitiveConfig, beanProperty: "boolProperty", value: "true" }) @Requires({ bean: PrimitiveConfig, beanProperty: "boolProperty", notEquals: "false" })'))
            .find { it.key.startsWith('$ProductFactory$Product') }.value

        expect:
        definition.annotationMetadata.getAnnotationValuesByType(Requires)*.stringValue("beanProperty")*.get() == ["boolProperty", "boolProperty"]
    }

    void "a property of a bean that is no configuration class, by its getter or its accessor"() {
        given:
        ApplicationContext context = buildContext('''
import { Property, Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class NotConfiguration {
    @Property({ name: "test.string-property", defaultValue: "disabled" })
    private injected!: string;

    getCount(): int {
        return 0;
    }

    isOn(): boolean {
        return false;
    }

    get text(): string {
        return this.injected;
    }
}

@Singleton
@Requires({ bean: NotConfiguration, beanProperty: "count", value: "0" })
@Requires({ bean: NotConfiguration, beanProperty: "on", value: "false" })
@Requires({ bean: NotConfiguration, beanProperty: "text", value: "enabled" })
export class MyBean {
}

@Singleton
@Requires({ bean: NotConfiguration, beanProperty: "text", value: "disabled" })
export class OtherBean {
}
''', ["test.string-property": "enabled"])

        expect:
        missing(context, "app.MyBean") == []
        missing(context, "app.OtherBean") != []

        cleanup:
        context.close()
    }

    void "a property that a bean does not have fails the build"() {
        expect: "a field is not one, as Java does not read it"
        buildErrors("app", '''
import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class NotConfiguration {
    count: int = 0;
}

@Singleton
@Requires({ bean: NotConfiguration, beanProperty: "count", value: "0" })
export class MyBean {
}
''').any { it.contains("Bean property [count] is not available on bean [app.NotConfiguration]") }
    }

    @PendingFeature(reason = "The element of a TypeScript interface that extends a Java interface has no methods of the Java interface")
    void "a property that a Java interface gives a TypeScript interface"() {
        given:
        ApplicationContext context = buildContext('''
import { Requires } from "java:io.micronaut.context.annotation";
import { Toggleable } from "java:io.micronaut.core.util";
import { Singleton } from "java:jakarta.inject";

export interface Configuration extends Toggleable {
    name(): string;
}

@Singleton
export class ConfigurationImpl implements Configuration {
    name(): string {
        return "name";
    }

    isEnabled(): boolean {
        return false;
    }
}

@Singleton
@Requires({ bean: Configuration, beanProperty: "enabled", value: "true" })
export class MyBean {
}

@Singleton
@Requires({ bean: Configuration, beanProperty: "enabled", value: "false" })
export class OtherBean {
}
''')

        expect:
        missing(context, "app.MyBean") != []
        missing(context, "app.OtherBean") == []

        cleanup:
        context.close()
    }
}
