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
 * The JSON schemas of the configuration that are written beside the classes of the TypeScript that binds it.
 */
class ConfigurationJsonSchemaSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String NUMBERS = 'import type { int, long } from "micronaut";'

    void "the schema of a configuration class"() {
        given:
        Map schema = schema("MyProps", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

/** My props */
@ConfigurationProperties("foo.bar")
export class MyProps {
    host: string | null = null;
    port: int = 8080;
}
''')

        expect:
        schema['$schema'] == "https://json-schema.org/draft/2020-12/schema"
        schema['$id'] == "urn:micronaut:config:app.MyProps"
        schema.title == "app.MyProps"
        schema['x-micronaut'].prefix == "foo.bar"
        schema.type == "object"
        schema.get("properties").host.type == "string"
        schema.get("properties").port.type == "integer"
    }

    void "the schema of a class for each entry of the configuration"() {
        given:
        Map map = schema("Ds", '''
import { EachProperty } from "java:io.micronaut.context.annotation";
import type { URI } from "java:java.net";

@EachProperty("dataSources")
export class Ds {
    url: URI | null = null;
}
''')
        Map list = schema("Buckets", '''
import { EachProperty } from "java:io.micronaut.context.annotation";

@EachProperty({ value: "buckets", list: true })
export class Buckets {
    region: string | null = null;
}
''')

        expect: "of a map"
        map['x-micronaut'].kind == "each-property"
        map['x-micronaut'].container == "map"
        map['x-micronaut'].prefix == "data-sources"
        map.type == "object"
        map.minProperties == 1
        map.additionalProperties['$ref'] == '#/$defs/Entry'
        map['$defs'].Entry.type == "object"
        map['$defs'].Entry.get("properties").url.format == "uri"

        and: "and of a list"
        list['x-micronaut'].kind == "each-property"
        list['x-micronaut'].container == "list"
        list.type == "array"
        list.minItems == 1
        list.items['$ref'] == '#/$defs/Entry'
        list['$defs'].Entry.get("properties").region.type == "string"
    }

    void "a configuration class that extends another one has a schema of its own"() {
        given:
        String source = '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("outer")
export class Outer {
    protected hidden = "hidden";
}

@ConfigurationProperties("inner")
export class Inner extends Outer {
    enabled = false;
}
'''
        Map outer = schema("Outer", source)
        Map inner = schema("Inner", source)

        expect:
        outer['x-micronaut'].prefix == "outer"
        outer.type == "object"
        inner['x-micronaut'].prefix == "outer.inner"
        inner.type == "object"
        inner.get("properties").keySet() == ["enabled"] as Set
        inner.get("properties").enabled.type == "boolean"
    }

    void "a property that is the size of something accepts one that is readable"() {
        given:
        Map properties = schema("Sizes", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { ReadableBytes } from "java:io.micronaut.core.convert.format";
import { Digits } from "java:jakarta.validation.constraints";

@ConfigurationProperties("sizes")
export class Sizes {
    @ReadableBytes
    maxRequestSize: long = 1;
    @ReadableBytes
    maxContentLength: int | null = null;
    @Digits({ integer: 7, fraction: 0 })
    @ReadableBytes
    chunkSize: int = 1;
    plain: long = 1;
}
''').get("properties")
        Map parameters = schema("ImmutableSizes", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { ReadableBytes } from "java:io.micronaut.core.convert.format";

@ConfigurationProperties("sizes")
export class ImmutableSizes {
    constructor(@ReadableBytes readonly maxSize: long, readonly plain: long) {
    }
}
''').get("properties")

        expect:
        ["max-request-size", "max-content-length", "chunk-size"].each { String name ->
            assert properties[name].type == ["integer", "string"]
            assert properties[name].format == "readable-bytes"
            assert properties[name].pattern == '^[+-]?[0-9]+([kKmMgG][bB])?$'
        }
        properties.plain.type == "integer"
        properties.plain.format == null
        parameters["max-size"].type == ["integer", "string"]
        parameters["max-size"].format == "readable-bytes"
        parameters.plain.type == "integer"
        parameters.plain.format == null
    }

    void "the types of the properties"() {
        given:
        Map properties = schema("Types", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import type { URI } from "java:java.net";
import type { Duration } from "java:java.time";
import type { Optional } from "java:java.util";

export enum Color { RED = "RED", GREEN = "GREEN", BLUE = "BLUE" }

@ConfigurationProperties("types")
export class Types {
    s = "";
    i: int = 1;
    l: long = 1;
    d = 1.5;
    b = false;
    uri: URI | null = null;
    dur: Duration | null = null;
    opt: Optional<int> | null = null;
    names: string[] = [];
    labels: Record<string, string> = {};
    color: Color | null = null;
    size: "small" | "large" = "small";
}
''').get("properties")

        expect:
        properties.s.type == "string"
        properties.i.type == "integer"
        properties.l.type == "integer"
        properties.d.type == "number"
        properties.b.type == "boolean"
        properties.uri.format == "uri"
        properties.dur.format == "duration"
        properties.opt.type == "integer"
        properties.names.type == "array"
        properties.names.items.type == "string"
        properties.labels.type == "object"
        properties.labels.additionalProperties.type == "string"
        properties.color.type == "string"
        properties.color.enum == ["RED", "GREEN", "BLUE"]
        properties.size.type == "string"
    }

    @PendingFeature(reason = "the static fields of a class are not part of its Java type")
    void "the defaults of the properties are the constants of the class"() {
        given:
        Map properties = schema("Consts", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("consts")
export class Consts {
    static readonly DEFAULT_I = 42;
    static readonly DEFAULT_STRING_VALUE = "hello";
    static readonly DEFAULT_B = true;

    i: int = Consts.DEFAULT_I;
    stringValue = Consts.DEFAULT_STRING_VALUE;
    b = Consts.DEFAULT_B;
}
''').get("properties")

        expect:
        properties.i.default == 42
        properties["string-value"].default == "hello"
        properties.b.default == true
    }

    void "the defaults of the properties are those of their annotations, of #form"() {
        given:
        Map properties = schema("Bound", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { provided } from "micronaut";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Min, NotNull } from "java:jakarta.validation.constraints";
import type { URI } from "java:java.net";

@ConfigurationProperties("bindable")
''' + source).get("properties")

        expect:
        properties.size.default == 64
        properties["max-pool-size"].default == 50
        properties.endpoint.default == "http://default"
        properties.endpoint.format == "uri"

        where:
        form             | source
        "fields"         | '''
export class Bound {
    @Bindable({ defaultValue: "64" })
    size: int = 0;
    @NotNull @Min(1) @Bindable({ defaultValue: "50" })
    maxPoolSize: int | null = null;
    @Bindable({ defaultValue: "http://default" })
    endpoint: URI | null = null;
}
'''
        "a constructor"  | '''
export class Bound {
    constructor(@Bindable({ defaultValue: "64" }) readonly size: int, @NotNull @Min(1) @Bindable({ defaultValue: "50" }) readonly maxPoolSize: int, @Bindable({ defaultValue: "http://default" }) readonly endpoint: URI) {
    }
}
'''
        "provided getters" | '''
export abstract class Bound {
    @Bindable({ defaultValue: "64" })
    getSize(): int {
        return provided();
    }
    @NotNull @Min(1) @Bindable({ defaultValue: "50" })
    getMaxPoolSize(): int {
        return provided();
    }
    @Bindable({ defaultValue: "http://default" })
    getEndpoint(): URI {
        return provided();
    }
}
'''
    }

    void "the constraints of the properties"() {
        given:
        Map schema = schema("Props", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { AssertFalse, AssertTrue, DecimalMax, DecimalMin, Digits, Email, Max, Min, NegativeOrZero, NotBlank, NotEmpty, NotNull, Pattern, Positive, Size } from "java:jakarta.validation.constraints";
import type { BigDecimal } from "java:java.math";

@ConfigurationProperties("props")
export class Props {
    @NotBlank @Size({ min: 2, max: 5 }) @Pattern({ regexp: "[a-z]+" }) @Email
    s: string | null = null;
    @NotNull
    must: string | null = null;
    maybe: string | null = null;
    @Min(10) @Max(100)
    a: int = 10;
    @DecimalMin({ value: "1.5", inclusive: false }) @DecimalMax({ value: "9.5", inclusive: false })
    b = 2;
    @Positive
    c: long = 1;
    @NegativeOrZero
    d: long = 0;
    @NotEmpty @Size({ min: 2, max: 4 })
    l: string[] = [];
    @NotEmpty @Size({ min: 1, max: 3 })
    m: Record<string, string> = {};
    @AssertTrue
    on = true;
    @AssertFalse
    off = false;
    @Digits({ integer: 3, fraction: 2 })
    amount: BigDecimal | null = null;
}
''')
        Map properties = schema.get("properties")

        expect:
        schema.required.containsAll(["s", "must"])
        !schema.required.contains("maybe")
        properties.s.minLength == 2
        properties.s.maxLength == 5
        properties.s.pattern == "[a-z]+"
        properties.s.format == "email"
        properties.a.minimum == 10
        properties.a.maximum == 100
        properties.b.exclusiveMinimum == 1.5
        properties.b.exclusiveMaximum == 9.5
        properties.c.exclusiveMinimum == 0
        properties.d.maximum == 0
        properties.l.minItems == 2
        properties.l.maxItems == 4
        properties.m.minProperties == 1
        properties.m.maxProperties == 3
        properties.on.const == true
        properties.off.const == false
        properties.amount.pattern.contains("\\d")
    }

    void "the constraints of the properties of each entry"() {
        given:
        Map entry = schema("Each", '''
import { EachProperty } from "java:io.micronaut.context.annotation";
import { NotEmpty, NotNull } from "java:jakarta.validation.constraints";

@EachProperty("things")
export class Each {
    @NotNull
    name: string | null = null;
    @NotEmpty
    names: string[] = [];
}
''')['$defs'].Entry

        expect:
        entry.required.contains("name")
        entry.get("properties").name.type == "string"
        entry.get("properties").names.minItems == 1
    }

    void "the allowed values of the properties, written as their type"() {
        given:
        java('''
package beside;

import io.micronaut.core.annotation.AllowedValues;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@AllowedValues({"debug", "info"})
@Retention(RetentionPolicy.RUNTIME)
public @interface Level {
}
''')
        Map properties = schema("Props", '''
import { Level } from "java:beside";
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { AllowedValues } from "java:io.micronaut.core.annotation";
import type { Optional } from "java:java.util";

export enum Color { RED = "RED", GREEN = "GREEN", BLUE = "BLUE" }

@ConfigurationProperties("props")
export class Props {
    @AllowedValues(["earliest", "latest", "none"])
    autoOffsetReset = "latest";
    name: string | null = null;
    @Level
    level: string | null = null;
    @AllowedValues(["1", "2", "4"])
    threads: int = 1;
    @AllowedValues(["0.5", "1.5"])
    ratio: number | null = null;
    @AllowedValues(["1.1", "2"])
    factor = 2;
    @AllowedValues("true")
    enabled = true;
    @AllowedValues(["a", "b"])
    list: string[] = [];
    @AllowedValues(["e", "f"])
    map: Record<string, string> = {};
    @AllowedValues(["g", "h"])
    optional: Optional<string> | null = null;
    @AllowedValues(["RED", "GREEN"])
    color: Color | null = null;
    any: Color | null = null;
    colors: Color[] = [];
}
''').get("properties")

        expect:
        properties["auto-offset-reset"].type == "string"
        properties["auto-offset-reset"].enum == ["earliest", "latest", "none"]
        properties.name.type == "string"
        !properties.name.containsKey("enum")
        properties.level.enum == ["debug", "info"]
        properties.threads.type == "integer"
        properties.threads.enum == [1, 2, 4]
        properties.ratio.type == "number"
        properties.ratio.enum == [0.5, 1.5]
        properties.factor.type == "number"
        properties.factor.enum == [1.1, 2.0]
        properties.enabled.type == "boolean"
        properties.enabled.enum == [true]
        properties.list.type == "array"
        properties.list.items == [type: "string", enum: ["a", "b"]]
        !properties.list.containsKey("enum")
        properties.map.type == "object"
        properties.map.additionalProperties == [type: "string", enum: ["e", "f"]]
        properties.optional.type == "string"
        properties.optional.enum == ["g", "h"]
        properties.color.type == "string"
        properties.color.enum == ["RED", "GREEN"]
        properties.any.enum == ["RED", "GREEN", "BLUE"]
        properties.colors.items == [type: "string", enum: ["RED", "GREEN", "BLUE"]]
    }

    void "the allowed values of each entry and of a constructor"() {
        given:
        Map each = schema("Topics", '''
import { EachProperty } from "java:io.micronaut.context.annotation";
import { AllowedValues } from "java:io.micronaut.core.annotation";

@EachProperty("topics")
export class Topics {
    @AllowedValues(["delete", "compact"])
    cleanupPolicy: string | null = null;
}
''')
        Map parameters = schema("Parameters", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { AllowedValues } from "java:io.micronaut.core.annotation";

@ConfigurationProperties("rec")
export class Parameters {
    constructor(@AllowedValues(["x", "y"]) readonly mode: string) {
    }
}
''')

        expect:
        each['$defs'].Entry.get("properties")["cleanup-policy"].enum == ["delete", "compact"]
        parameters.get("properties").mode.enum == ["x", "y"]
    }

    void "an allowed value that does not fit the type of the property fails the build, #type"() {
        expect:
        buildErrors("app", NUMBERS + '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { AllowedValues } from "java:io.micronaut.core.annotation";

export enum Color { RED = "RED", GREEN = "GREEN" }

@ConfigurationProperties("bad")
export class BadProps {
    @AllowedValues(VALUES)
    value: TYPE | null = null;
}
'''.replace("VALUES", values).replace("TYPE", type)).any { it.toString().contains(message) }

        where:
        type      | values         | message
        "int"     | '["1", "two"]' | "@AllowedValues value 'two' of property 'value' is not a valid java.lang.Integer"
        "int"     | '"2147483648"' | "@AllowedValues value '2147483648' of property 'value' is not a valid java.lang.Integer"
        "number"  | '"NaN"'        | "@AllowedValues value 'NaN' of property 'value' is not a valid java.lang.Double"
        "boolean" | '"yes"'        | "@AllowedValues value 'yes' of property 'value' is not a valid java.lang.Boolean"
        "Color"   | '"BLUE"'       | "@AllowedValues value 'BLUE' of property 'value' is not a constant of the enum: [RED, GREEN]"
    }

    private Map schema(String name, String source) {
        byte[] written = buildOutput("app", NUMBERS + source)["META-INF/micronaut-configuration-schemas/app." + name + ".json"]
        assert written != null
        return JsonMapper.createDefault().readValue(written, Argument.mapOf(String, Object))
    }
}
