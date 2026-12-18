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

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonValue
import io.micronaut.context.ApplicationContext
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.EnumElement
import io.micronaut.json.JsonMapper
import io.swagger.v3.oas.annotations.media.Schema

/**
 * What a visitor that describes an application to its callers reads from the elements of TypeScript sources, as the
 * one of Micronaut OpenAPI does. It cannot run the application, so it reads what a member of an enum is in JSON
 * and what a property starts as from annotations, as it does for Java sources. The second half is what the
 * description then promises: a property that a request leaves out is what the class starts it as.
 */
class ApiDescriptionSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String DRAFT = '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import { Schema } from "java:io.swagger.v3.oas.annotations.media";
import type { int } from "micronaut";

export enum Level {
    LOW = 1,
    HIGH = 2
}

export type Mode = "fast" | "very-slow";

@Serdeable
export class Draft {
    constructor(
        @Schema({ example: "a" }) readonly name: string,
        readonly code: string,
        readonly size: int = 8,
        @Schema({ description: "What it is called" }) readonly label: string = "none",
        readonly ratio: number = 0.5,
        readonly open: boolean = true,
        readonly mode: Mode = "very-slow",
        readonly tags: string[] = ["new"],
        readonly level: Level = Level.HIGH,
        readonly note: string | null = "kept",
    ) {
    }
}

@Singleton
export class Desk {
    read(draft: Draft): string {
        return [draft.name + draft.code, draft.size, draft.label, draft.ratio, draft.open, draft.mode, draft.tags.join("+"), draft.level === Level.HIGH, String(draft.note)].join(" ");
    }

    same(draft: Draft): Draft {
        return draft;
    }
}
'''

    void "the constants of an enum say what they are in JSON, and the enum which type that is: #kind"() {
        given:
        def seen = buildClassElement("app", source, "MyEnum") { ClassElement element ->
            EnumElement type = (EnumElement) element
            def valued = type.getEnclosedElements(ElementQuery.ALL_METHODS.annotated { it.isAnnotationPresent(JsonValue) })
            [type.elements()*.stringValue(JsonProperty)*.orElse(null), valued*.returnType*.name]
        }

        expect:
        seen == [values, [valueType]]

        where:
        kind         | source                                                  | values      | valueType
        "of strings" | 'export enum MyEnum { Small = "s", ExtraLarge = "xl" }' | ["s", "xl"] | "java.lang.String"
        "of numbers" | 'export enum MyEnum { Small, ExtraLarge = 5 }'          | ["0", "5"]  | "java.lang.Integer"
    }

    void "the constants of an alias of string literals say the literals"() {
        given:
        def seen = buildClassElement("app", '''
export type MyEnum = "small" | "extra-large";

export class Test {
    next(value: MyEnum): MyEnum {
        return value;
    }
}
''', "Test") { ClassElement element ->
            EnumElement type = (EnumElement) element.getEnclosedElement(ElementQuery.ALL_METHODS.named("next")).get().returnType
            def valued = type.getEnclosedElements(ElementQuery.ALL_METHODS.annotated { it.isAnnotationPresent(JsonValue) })
            [type.elements()*.stringValue(JsonProperty)*.orElse(null), valued*.returnType*.name]
        }

        expect:
        seen == [["small", "extra-large"], ["java.lang.String"]]
    }

    void "a property that starts as a value is not required of a caller, and says a default that is a literal"() {
        given:
        Map<String, List<String>> seen = buildClassElement("app", DRAFT, "Draft") { ClassElement element ->
            element.beanProperties.collectEntries { property ->
                [property.name, [property.stringValue(Schema, "requiredMode").orElse(null), property.stringValue(Schema, "defaultValue").orElse(null),
                                 property.stringValue(Schema, "description").orElse(null)]]
            }
        }

        expect: "a property without a default says nothing"
        seen.code == [null, null, null]

        and: "one that the source describes is required, since its type has no null"
        seen.name == ["REQUIRED", null, null]

        and: "a literal is the default, beside what the source says of the property itself"
        seen.size == ["NOT_REQUIRED", "8", null]
        seen.label == ["NOT_REQUIRED", "none", "What it is called"]
        seen.ratio == ["NOT_REQUIRED", "0.5", null]
        seen.open == ["NOT_REQUIRED", "true", null]
        seen.mode == ["NOT_REQUIRED", "very-slow", null]

        and: "what an expression computes is known to JavaScript only: the property may still be left out"
        seen.tags == ["NOT_REQUIRED", null, null]
        seen.level == ["NOT_REQUIRED", null, null]
    }

    void "a property that a request leaves out is what the class starts it as"() {
        given:
        ApplicationContext context = buildContext(DRAFT, [:], true)
        CompiledIntrospections.register(context)
        JsonMapper mapper = context.getBean(JsonMapper)
        Class<?> type = context.classLoader.loadClass("app.Draft")
        def desk = getBean(context, "app.Desk")

        when: "Java creates the object, with nothing for what the request does not have"
        def draft = mapper.readValue('{"name":"a","code":"1"}', type)

        then: "a literal is what Java starts the property as"
        draft.size == 8
        draft.label == "none"
        draft.ratio == 0.5d
        draft.open

        and: "JavaScript computes the rest, where the object reaches it. A property that may be null is null"
        desk.read(draft) == "a1 8 none 0.5 true very-slow new true null"
        new String(mapper.writeValueAsBytes(desk.same(draft))) == '{"name":"a","code":"1","size":8,"label":"none","ratio":0.5,"open":true,"mode":"very-slow","tags":["new"],"level":2}'

        when: "the request says each of them"
        def given = mapper.readValue('{"name":"b","code":"2","size":0,"label":"","ratio":0,"open":false,"mode":"fast","tags":["old"],"level":1,"note":"said"}', type)

        then: "what it says stands, also where that is zero, empty or false"
        desk.read(given) == "b2 0  0 false fast old false said"

        cleanup:
        context?.close()
    }
}
