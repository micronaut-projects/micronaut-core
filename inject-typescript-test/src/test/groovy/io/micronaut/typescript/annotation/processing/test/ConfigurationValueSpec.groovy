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
import spock.lang.PendingFeature

/**
 * The values of the configuration that a class is injected with.
 */
class ConfigurationValueSpec extends AbstractTypeScriptTypeElementSpec {

    @PendingFeature(reason = "The field of the Java type has a name of its own, and the definition sets the one of the source")
    void "an injected field has a name that is a word of Java"() {
        given:
        ApplicationContext context = buildContext('''
import { Property } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Test {
    @Property({ name: "a.number" })
    private int!: int;

    read(): int {
        return this.int;
    }
}
''', ["a.number": 3])

        expect:
        getBean(context, "app.Test").read() == 3

        cleanup:
        context.close()
    }

    void "values of the configuration in a constructor, in fields and in methods, with a default and as a map"() {
        given:
        ApplicationContext context = buildContext('''
import { Property } from "java:io.micronaut.context.annotation";
import { MapFormat } from "java:io.micronaut.core.convert.format";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class ByConstructor {
    constructor(@Property({ name: "my.map" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) private readonly values: Map<string, string>,
                @Property({ name: "my.string" }) private readonly text: string,
                @Property({ name: "my.int" }) private readonly number: int,
                @Property({ name: "foo", defaultValue: "10" }) private readonly byDefault: int,
                @Property({ name: "my.nullable" }) private readonly absent: string | null) {
    }

    read(): string {
        return `${[...this.values].join(";")} ${this.text} ${this.number} ${this.byDefault} ${this.absent}`;
    }
}

@Singleton
export class ByField {
    @Property({ name: "my.map" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) private values!: Map<string, string>;
    @Property({ name: "my.map" }) private nested!: Record<string, unknown>;
    @Property({ name: "my.multi-value-map" }) private multiple!: Map<string, string[]>;
    @Property({ name: "my.string" }) @Inject private text!: string;
    @Property({ name: "my.int" }) private number!: int;
    @Inject @Property({ name: "foo", defaultValue: "10" }) private byDefault!: int;
    @Property({ name: "my.nullable" }) private absent: string | null = null;

    read(): string {
        return `${[...this.values].join(";")} ${this.text} ${this.number} ${this.byDefault} ${this.absent}`;
    }

    others(): string {
        return `${this.nested["one"]} ${this.multiple.get("one")?.join("+")} ${this.multiple.get("two")?.join("+")}`;
    }
}

@Singleton
export class ByMethod {
    private values = new Map<string, string>();
    private text = "";
    private number = 0;
    private byDefault = 0;
    private absent: string | null = "none";

    @Inject
    setValues(@Property({ name: "my.map" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) values: Map<string, string>): void {
        this.values = values;
    }

    @Inject
    setOthers(@Property({ name: "my.string" }) text: string, @Property({ name: "my.int" }) number: int, @Property({ name: "foo", defaultValue: "10" }) byDefault: int,
              @Property({ name: "my.nullable" }) absent: string | null): void {
        this.text = text;
        this.number = number;
        this.byDefault = byDefault;
        this.absent = absent;
    }

    read(): string {
        return `${[...this.values].join(";")} ${this.text} ${this.number} ${this.byDefault} ${this.absent}`;
    }
}

export class PropertyOnly {
    @Property({ name: "my.int" })
    number!: int;
}
''', ["my.string": "foo", "my.int": 10, "my.map.one": "one", "my.map.one.two": "two", "my.multi-value-map.one": ["one", "two", "three"], "my.multi-value-map.two": ["two"]])

        expect:
        ["ByConstructor", "ByField", "ByMethod"].every { getBean(context, "app." + it).read() == "one,one;one.two,two foo 10 10 null" }
        getBean(context, "app.ByField").others() == "one one+two+three two"

        and: "a class with nothing but such a field is a bean"
        getBean(context, "app.PropertyOnly").number == 10

        cleanup:
        context.close()
    }

    void "a map of the configuration has the entries without a value where its values may be null"() {
        given:
        Map<String, Object> properties = new LinkedHashMap<>(["my.nulls.present": "one"])
        properties["my.nulls.absent"] = null
        ApplicationContext context = buildContext('''
import { Property } from "java:io.micronaut.context.annotation";
import { MapFormat } from "java:io.micronaut.core.convert.format";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
    @Property({ name: "my.nulls" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) objects!: Map<string, unknown | null>;
    @Property({ name: "my.nulls" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) nonNull!: Map<string, object>;
    @Property({ name: "my.nulls" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) strings!: Map<string, string>;
}
''', properties)
        def bean = getBean(context, "app.Test")

        expect:
        bean.nonNull == [present: "one"]
        bean.strings == [present: "one"]
        bean.objects.get("present") == "one"

        cleanup:
        context.close()
    }

    void "a value that may be absent: #properties"() {
        given:
        ApplicationContext context = buildContext('''
import { Property } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { OptionalDouble, OptionalInt, OptionalLong } from "java:java.util";
import type { int, JavaOptional, long } from "micronaut";

@Singleton
export class WithOptionals {
    @Property({ name: "string.prop" }) private text!: JavaOptional<string>;
    @Property({ name: "integer.prop" }) private optionalInt!: OptionalInt;
    @Property({ name: "long.prop" }) private optionalLong!: OptionalLong;
    @Property({ name: "double.prop" }) private optionalDouble!: OptionalDouble;
    @Property({ name: "integer.prop" }) private number: int | null = null;
    @Property({ name: "double.prop" }) private fraction: number | null = null;

    constructor(@Property({ name: "integer.prop" }) private readonly fromConstructor: OptionalInt,
                @Property({ name: "long.prop" }) private readonly longFromConstructor: long | null,
                @Property({ name: "double.prop" }) private readonly doubleFromConstructor: number | null) {
    }

    read(): string {
        return [this.text.isPresent() ? this.text.get() : "-", this.optionalInt.isPresent() ? this.optionalInt.getAsInt() : "-",
            this.optionalLong.isPresent() ? this.optionalLong.getAsLong() : "-", this.optionalDouble.isPresent() ? this.optionalDouble.getAsDouble() : "-",
            this.number ?? "-", this.fraction ?? "-", this.fromConstructor.isPresent() ? this.fromConstructor.getAsInt() : "-",
            this.longFromConstructor ?? "-", this.doubleFromConstructor ?? "-"].join(" ");
    }
}
''', properties)

        expect:
        getBean(context, "app.WithOptionals").read() == expected

        cleanup:
        context.close()

        where:
        properties                                                                                      | expected
        [:]                                                                                             | "- - - - - - - - -"
        ["long.prop": 4000000000L, "double.prop": "10.5", "integer.prop": "10", "string.prop": "good"]  | "good 10 4000000000 10.5 10 10.5 10 4000000000 10.5"
    }
}
