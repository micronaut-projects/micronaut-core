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

import io.micronaut.core.type.Argument
import io.micronaut.json.JsonMapper
import spock.lang.PendingFeature

/**
 * The metadata of the configuration that is written beside the classes of the TypeScript that binds it, which the
 * editors read.
 */
class ConfigurationMetadataSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String NUMBERS = 'import type { int, long } from "micronaut";'

    void "the constructor of a configuration class, with the descriptions of its comment"() {
        expect:
        metadata('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

/**
 *  My Configuration description.
 */
@ConfigurationProperties("test")
export class MyProperties {
    /**
     * @param name The name of the config
     * @param age The age of the config
     */
    constructor(readonly name: string, readonly age: int) {
    }
}

/**
 * The nested one.
 */
@ConfigurationProperties("test.nested")
export class NestedConfig {
    constructor(
        /** The number. */
        readonly num: int,
        readonly plain: string | null
    ) {
    }
}
''') == [
            groups    : [
                [name: "test", type: "app.MyProperties", description: "My Configuration description."],
                [name: "test.nested", type: "app.NestedConfig", description: "The nested one."]],
            properties: [
                [name: "test.name", type: "java.lang.String", sourceType: "app.MyProperties", description: "The name of the config"],
                [name: "test.age", type: "int", sourceType: "app.MyProperties", description: "The age of the config"],
                [name: "test.nested.num", type: "int", sourceType: "app.NestedConfig", description: "The number."],
                [name: "test.nested.plain", type: "java.lang.String", sourceType: "app.NestedConfig"]]]
    }

    void "the fields of a configuration class, with the descriptions of their comments"() {
        expect:
        metadata('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import type { Duration } from "java:java.time";

/**
 *  My Configuration description.
 *
 */
@ConfigurationProperties("test")
export class MyProperties {
    /** The name, which is Fred if nothing says so. */
    name = "Fred";
    /**
     * The age
     */
    age: int = 1;
    ageInYears: number | null = null;
    timeout: Duration | null = null;
    names: string[] = [];
    readonly fixed = "fixed";
    private hidden = "hidden";
}
''') == [
            groups    : [[name: "test", type: "app.MyProperties", description: "My Configuration description."]],
            properties: [
                [name: "test.name", type: "java.lang.String", sourceType: "app.MyProperties", description: "The name, which is Fred if nothing says so."],
                [name: "test.age", type: "int", sourceType: "app.MyProperties", description: "The age"],
                [name: "test.age-in-years", type: "java.lang.Double", sourceType: "app.MyProperties"],
                [name: "test.timeout", type: "java.time.Duration", sourceType: "app.MyProperties"],
                [name: "test.names", type: "java.util.List", sourceType: "app.MyProperties"]]]
    }

    void "the provided getters of a configuration class, with the descriptions of their comments"() {
        expect:
        metadata('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("test")
export abstract class MyProperties {
    /**
     * Get the name.
     *
     * @returns The name
     */
    abstract getName(): string;

    /**
     * The age
     */
    abstract getAge(): int;
}
''') == [
            groups    : [[name: "test", type: "app.MyProperties"]],
            properties: [
                [name: "test.name", type: "java.lang.String", sourceType: "app.MyProperties", description: "Get the name."],
                [name: "test.age", type: "int", sourceType: "app.MyProperties", description: "The age"]]]
    }

    @PendingFeature(reason = "ConfigurationMetadataWriterVisitor visits the builder of a property with a getter again for its field, as it does for such a Java class")
    void "a builder of Java is there once, #members"() {
        given:
        java('''
package beside;

public class Built {

    private String foo;
    private String bar;
    private int num;
    private Long old;

    private Built() {
    }

    public static Built build() {
        return new Built();
    }

    public void setFoo(String foo) {
        this.foo = foo;
    }

    public String getFoo() {
        return foo;
    }

    public void setBar(String bar) {
        this.bar = bar;
    }

    public String getBar() {
        return bar;
    }

    public void setNum(int num) {
        this.num = num;
    }

    public int getNum() {
        return num;
    }

    @Deprecated
    public void setOld(Long old) {
        this.old = old;
    }

    public Long getOld() {
        return old;
    }
}
''')

        when:
        Map metadata = metadata('''
import { Built } from "java:beside";
import { ConfigurationBuilder, ConfigurationProperties } from "java:io.micronaut.context.annotation";
import type { URI } from "java:java.net";

@ConfigurationProperties("test")
export class MyProperties {
    uri: URI | null = null;

    @ConfigurationBuilder(MEMBERS)
    test: Built = Built.build();
}
'''.replace("MEMBERS", members))

        then:
        metadata == [
            groups    : [
                [name: "test", type: "app.MyProperties"],
                [name: group, type: "beside.Built"]],
            properties: [[name: "test.uri", type: "java.net.URI", sourceType: "app.MyProperties"]] +
                names.collect { [name: group + "." + it, type: it == "num" ? "int" : "java.lang.String", sourceType: "beside.Built"] }]

        where:
        members                               | group          | names
        ""                                    | "test"         | ["foo", "bar", "num"]
        '{ factoryMethod: "build" }'          | "test"         | ["foo", "bar", "num"]
        '{ includes: ["foo"] }'               | "test"         | ["foo"]
        '{ configurationPrefix: "options" }'  | "test.options" | ["foo", "bar", "num"]
    }

    @PendingFeature(reason = "ConfigurationMetadataWriterVisitor visits the builder of a property with a getter again for its field, as it does for such a Java class")
    void "a builder of Java whose methods have a prefix and may have no parameters"() {
        given:
        java('''
package beside;

public class Options {

    private final StringBuilder calls = new StringBuilder();

    public Options withName(String name) {
        calls.append(name);
        return this;
    }

    public Options withTimeout(java.time.Duration timeout) {
        calls.append(timeout);
        return this;
    }

    public Options withMetrics() {
        calls.append("metrics");
        return this;
    }

    public String calls() {
        return calls.toString();
    }
}
''')

        expect:
        metadata('''
import { Options } from "java:beside";
import { ConfigurationBuilder, ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("neo4j.test")
export class Neo4jProperties {
    @ConfigurationBuilder({ prefixes: ["with"], allowZeroArgs: true })
    options = new Options();
}
''') == [
            groups    : [
                [name: "neo4j.test", type: "app.Neo4jProperties"],
                [name: "neo4j.test", type: "beside.Options"]],
            properties: [
                [name: "neo4j.test.name", type: "java.lang.String", sourceType: "beside.Options"],
                [name: "neo4j.test.timeout", type: "java.time.Duration", sourceType: "beside.Options"],
                [name: "neo4j.test.metrics", type: "boolean", sourceType: "beside.Options"]]]
    }

    void "the properties of a builder of Java, with and without a prefix"() {
        given:
        java('''
package beside;

public class Options {

    private final StringBuilder calls = new StringBuilder();

    public Options withName(String name) {
        calls.append(name);
        return this;
    }

    public Options withTimeout(java.time.Duration timeout) {
        calls.append(timeout);
        return this;
    }

    public Options withMetrics() {
        calls.append("metrics");
        return this;
    }

    @Deprecated
    public Options withOld(String old) {
        calls.append(old);
        return this;
    }
}
''')

        expect:
        metadata('''
import { Options } from "java:beside";
import { ConfigurationBuilder, ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("neo4j")
export class Neo4jProperties {
    @ConfigurationBuilder({ prefixes: ["with"], allowZeroArgs: true })
    options = new Options();

    @ConfigurationBuilder({ configurationPrefix: "other", prefixes: ["with"], excludes: ["timeout"] })
    other = new Options();
}
''').get("properties") as Set == [
            [name: "neo4j.name", type: "java.lang.String", sourceType: "beside.Options"],
            [name: "neo4j.timeout", type: "java.time.Duration", sourceType: "beside.Options"],
            [name: "neo4j.metrics", type: "boolean", sourceType: "beside.Options"],
            [name: "neo4j.other.name", type: "java.lang.String", sourceType: "beside.Options"]] as Set
    }

    void "a list of a class that is not configuration itself is one property"() {
        expect:
        metadata('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class InnerVal {
    expireUnsignedSeconds: int | null = null;
}

@ConfigurationProperties("foo.bar")
export class MyConfigInner {
    innerVals: InnerVal[] = [];
}
''') == [
            groups    : [[name: "foo.bar", type: "app.MyConfigInner"]],
            properties: [[name: "foo.bar.inner-vals", type: "java.util.List", sourceType: "app.MyConfigInner"]]]
    }

    void "a configuration class that extends another one is below it"() {
        given:
        Map metadata = metadata('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("parent")
export class ParentConfig {
}

@ConfigurationProperties("foo.bar")
export class MyConfig extends ParentConfig {
    host: string | null = null;
}

@ConfigurationProperties("baz")
export class ChildConfig extends MyConfig {
    stuff: string | null = null;
}
''')

        expect:
        metadata.groups == [
            [name: "parent", type: "app.ParentConfig"],
            [name: "parent.foo.bar", type: "app.MyConfig"],
            [name: "parent.foo.bar.baz", type: "app.ChildConfig"]]
        metadata.get("properties") == [
            [name: "parent.foo.bar.host", type: "java.lang.String", sourceType: "app.MyConfig"],
            [name: "parent.foo.bar.baz.stuff", type: "java.lang.String", sourceType: "app.ChildConfig"]]
    }

    void "the properties a configuration class has of a class that is data alone are its own"() {
        expect:
        metadata('''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class SuperAbc {
    stuff: string | null = null;
}

@ConfigurationProperties("foo.bar.abc")
export class Abc extends SuperAbc {
}
''') == [
            groups    : [[name: "foo.bar.abc", type: "app.Abc"]],
            properties: [[name: "foo.bar.abc.stuff", type: "java.lang.String", sourceType: "app.Abc"]]]
    }

    private Map metadata(String source) {
        byte[] written = buildOutput("app", NUMBERS + source)["META-INF/spring-configuration-metadata.json"]
        assert written != null
        return JsonMapper.createDefault().readValue(written, Argument.mapOf(String, Object))
    }
}
