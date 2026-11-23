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

import java.time.Duration

/**
 * Configuration classes with builders the configuration is bound to: builders of Java, and classes of TypeScript.
 */
class ConfigurationBuilderSpec extends AbstractTypeScriptTypeElementSpec {

    private static final Map<String, Object> PROPERTIES = ["test.props.manufacturer": "Toyota", "test.props.model": "Supra", "test.props.timeout": "6s",
        "test.props.idle": "7s", "test.props.logging": true, "test.props.options.manufacturer": "Honda", "test.props.uri": "http://localhost"]

    private void engineClass() {
        java('''
package beside;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

public class Engine {
    private final Builder builder;

    Engine(Builder builder) {
        this.builder = builder;
    }

    public String getManufacturer() {
        return builder.manufacturer;
    }

    public String getModel() {
        return builder.model;
    }

    public Duration getTimeout() {
        return builder.timeout;
    }

    public long getIdle() {
        return builder.idle;
    }

    public boolean isLogging() {
        return builder.logging;
    }

    public static Builder builder() {
        return new Builder();
    }

    public abstract static class AbstractBuilder<T> {
        String manufacturer;

        public T withManufacturer(String manufacturer) {
            this.manufacturer = manufacturer;
            return (T) this;
        }
    }

    public static class Builder extends AbstractBuilder<Builder> {
        private String model;
        private Duration timeout;
        private long idle;
        private boolean logging;

        public Builder withModel(String model) {
            this.model = model;
            return this;
        }

        public Builder withTimeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        public Builder withIdle(long time, TimeUnit unit) {
            this.idle = unit.toMillis(time);
            return this;
        }

        public Builder withLogging() {
            this.logging = true;
            return this;
        }

        public Engine build() {
            return new Engine(this);
        }
    }
}
''')
    }

    void "the configuration is bound to a builder of Java: #field"() {
        given:
        engineClass()
        ApplicationContext context = buildContext('''
import { Engine } from "java:beside";
import { ConfigurationBuilder, ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { AccessorsStyle } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@ConfigurationProperties("test.props")
export class Props {
    uri: string | null = null;

    FIELD
}

@Singleton
export class Reader {
    constructor(private readonly props: Props) {
    }

    read(): string {
        const engine = this.props.builder.build();
        return `${engine.getManufacturer()} ${engine.getModel()} ${engine.getIdle()} ${this.props.uri}`;
    }
}
'''.replace("FIELD", field), PROPERTIES)
        def props = getBean(context, "app.Props")
        def engine = props.builder.build()

        expect: "the Java object has what is configured, and so has the object a class is given"
        [engine.manufacturer, engine.model, engine.timeout, engine.idle, engine.logging] == values
        props.uri == "http://localhost"
        getBean(context, "app.Reader").read() == "${values[0]} ${values[1]} ${values[3]} http://localhost".toString()

        cleanup:
        context.close()

        where:
        field                                                                                                                               | values
        '@ConfigurationBuilder({ prefixes: ["with"] }) builder = Engine.builder();'                                                         | ["Toyota", "Supra", Duration.ofSeconds(6), 7000, false]
        '@ConfigurationBuilder({ prefixes: "with", allowZeroArgs: true }) builder: Engine.Builder = Engine.builder();'                      | ["Toyota", "Supra", Duration.ofSeconds(6), 7000, true]
        '@ConfigurationBuilder({ prefixes: "with", allowZeroArgs: true }) builder = new Engine.Builder();'                                  | ["Toyota", "Supra", Duration.ofSeconds(6), 7000, true]
        '@ConfigurationBuilder({ prefixes: "with", includes: "model" }) builder = Engine.builder();'                                        | [null, "Supra", null, 0, false]
        '@ConfigurationBuilder({ prefixes: "with", excludes: ["model", "idle"] }) builder = Engine.builder();'                              | ["Toyota", null, Duration.ofSeconds(6), 0, false]
        '@ConfigurationBuilder({ prefixes: "with", configurationPrefix: "options" }) builder = Engine.builder();'                           | ["Honda", null, null, 0, false]
        '@ConfigurationBuilder({ prefixes: "with", value: "options" }) builder = Engine.builder();'                                         | ["Honda", null, null, 0, false]
        '@ConfigurationBuilder({ allowZeroArgs: true }) @AccessorsStyle({ writePrefixes: "with" }) builder = Engine.builder();'             | ["Toyota", "Supra", Duration.ofSeconds(6), 7000, true]
    }

    void "a class with a constructor of properties has builders too, each with a prefix of its own"() {
        given:
        engineClass()
        ApplicationContext context = buildContext('''
import { Engine } from "java:beside";
import { ConfigurationBuilder, ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("team")
export class Team {
    @ConfigurationBuilder({ value: "primary", prefixes: "with" })
    primary = Engine.builder();

    @ConfigurationBuilder({ value: "backup", prefixes: "with" })
    backup = Engine.builder();

    constructor(readonly name: string) {
    }
}
''', ["team.name": "Micronaut", "team.primary.manufacturer": "Toyota", "team.backup.manufacturer": "Honda"])
        def team = getBean(context, "app.Team")

        expect:
        team.name == "Micronaut"
        team.primary.build().manufacturer == "Toyota"
        team.backup.build().manufacturer == "Honda"

        cleanup:
        context.close()
    }

    private ApplicationContext bound(String source, Map<String, Object> properties) {
        return buildContext('''
import { ConfigurationBuilder, ConfigurationProperties, EachProperty } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Deprecated } from "java:java.lang";
import { Duration } from "java:java.time";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Other {
}
''' + source, properties)
    }

    void "the configuration is bound to the properties of a builder of TypeScript"() {
        given:
        ApplicationContext context = bound('''
export enum Foo {
    BAR = "BAR",
    BAZ = "BAZ"
}

@Introspected
export class Something {
    foo: string | null = null;
    bar: int = 1;
    other: string = "other";
    foos: Set<Foo> | null = null;
}

@ConfigurationProperties("test")
export class Props {
    uri: string | null = null;

    @ConfigurationBuilder
    one: Something = new Something();

    @ConfigurationBuilder({ includes: "foo" })
    two = new Something();

    @ConfigurationBuilder({ value: "three", excludes: "foo" })
    three = new Something();
}

@Singleton
export class Reader {
    constructor(private readonly props: Props) {
    }

    read(): string {
        return `${this.props.one.foo} ${this.props.one.bar} ${this.props.one.foos?.has(Foo.BAZ)} ${this.props.two.bar} ${this.props.one instanceof Something}`;
    }
}
''', ["test.uri": "here", "test.foo": "good", "test.bar": "10", "test.foos": "BAZ", "test.three.foo": "bad", "test.three.bar": "20"])
        def props = getBean(context, "app.Props")

        expect:
        props.uri == "here"
        [props.one.foo, props.one.bar, props.one.other] == ["good", 10, "other"]
        props.one.foos*.name() == ["BAZ"]
        [props.two.foo, props.two.bar, props.two.foos] == ["good", 1, null]
        [props.three.foo, props.three.bar] == [null, 20]
        getBean(context, "app.Reader").read() == "good 10 true 1 true"

        cleanup:
        context.close()
    }

    void "the configuration is bound by the methods of a builder of TypeScript that have the prefix: #prefix"() {
        given:
        ApplicationContext context = bound('''
@Introspected
export class Bucket {
    constructor(readonly name: string, readonly timeout: string) {
    }
}

@Introspected
export class BucketBuilder {
    called = "none";
    waiting: Duration | null = null;

    METHODName(name: string): BucketBuilder {
        this.called = name;
        return this;
    }

    METHODTimeout(timeout: Duration): BucketBuilder {
        this.waiting = timeout;
        return this;
    }

    METHODEverything(): BucketBuilder {
        this.called = "everything";
        return this;
    }

    @Deprecated
    METHODOld(name: string): BucketBuilder {
        this.called = name;
        return this;
    }

    build(): Bucket {
        return new Bucket(this.called, String(this.waiting));
    }
}

@EachProperty({ value: "buckets", list: true })
export class BucketConfiguration {
    @ConfigurationBuilder({ prefixes: [PREFIX] })
    bucket = new BucketBuilder();
}

@Singleton
export class Reader {
    constructor(private readonly buckets: BucketConfiguration[]) {
    }

    read(): string {
        return this.buckets.map(each => each.bucket.build()).map(each => `${each.name} ${each.timeout}`).sort().join(", ");
    }
}
'''.replace("PREFIX", prefix).replaceAll(/METHOD(\w)/, { List<String> found -> prefix == '""' ? found[1].toLowerCase() : "with" + found[1] }),
            ["buckets": [["name": "xyz", "timeout": "6s"], ["name": "bar", "old": "old", "everything": true]]])
        def buckets = context.getBeansOfType(context.classLoader.loadClass("app.BucketConfiguration"))

        expect: "each runs on the object the Java copy stands for, and what it assigns is read back"
        buckets*.bucket*.build()*.name.sort() == ["bar", "xyz"]
        buckets*.bucket*.waiting as Set == [Duration.ofSeconds(6), null] as Set
        getBean(context, "app.Reader").read() == "bar null, xyz PT6S"

        cleanup:
        context.close()

        where:
        prefix << ['""', '"with"']
    }

    void "a builder that a static method of its class makes"() {
        given:
        ApplicationContext context = bound('''
@Introspected
export class Something {
    foo: string | null = null;

    static build(): Something {
        return new Something();
    }
}

@ConfigurationProperties("test")
export class Props {
    @ConfigurationBuilder({ factoryMethod: "build" })
    something!: Something;
}
''', ["test.foo": "good"])

        expect:
        getBean(context, "app.Props").something.foo == "good"

        cleanup:
        context.close()
    }

    void "a builder that Java cannot reach is refused, and a readonly one pointed out"() {
        given:
        String source = '''
import { ConfigurationBuilder, ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Something {
    foo: string | null = null;
}

@ConfigurationProperties("test")
export class Props {
    @ConfigurationBuilder
    MODIFIER something = new Something();
}
'''

        expect:
        buildErrors("app", source.replace("MODIFIER", "private")).any { it.contains("The field [something] of [app.Props] is a builder the configuration is bound to, but it is private or protected") }
        buildWarnings("app", source.replace("MODIFIER", "readonly")).any { it.contains("The field [something] of [app.Props] is readonly, so the configuration is not bound to it") }
        buildErrors("app", source.replace("MODIFIER", "")) == []
    }

    void "a class whose objects are data cannot extend a Java class, which has state of its own"() {
        given:
        java('''
package beside;

import io.micronaut.context.annotation.ConfigurationProperties;

@ConfigurationProperties("session")
public class SessionConfiguration {
    private String name;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }
}
''')

        expect:
        buildErrors("app", '''
import { SessionConfiguration } from "java:beside";
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("redis")
export class RedisConfiguration extends SessionConfiguration {
    writeMode = "batch";
}
''').any { it.contains("The objects of [app.RedisConfiguration] are data") && it.contains("but the class extends the Java class [beside.SessionConfiguration], whose state no copy keeps") }
    }
}
