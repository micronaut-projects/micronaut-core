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

import io.micronaut.context.typescript.Checked
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.MethodElement
import io.swagger.v3.oas.annotations.media.Schema

/**
 * What the build makes of a library of schemas, as Zod is one: a type the library works out of a value is the data
 * the checker makes of it, and a parameter that a schema checks is to Java whatever arrives, with an annotation
 * that names the type of what the schema takes. The library here is declared and nothing more, since the build
 * runs none of it; what a check does when the application runs is tried in the test suite.
 */
class SchemaCheckSpec extends AbstractTypeScriptTypeElementSpec {

    // A library as the compiler sees it: a schema says what it takes and what it answers with, and a type of the
    // library reads either from the type of a schema
    private static final String LIBRARY = '''\
declare module "tiny-schema" {
    export interface Schema<I, O> {
        readonly "~standard": {
            readonly version: 1;
            readonly vendor: string;
            readonly validate: (value: unknown) => { readonly value: O } | { readonly issues: ReadonlyArray<{ readonly message: string }> };
            readonly types?: { readonly input: I; readonly output: O } | undefined;
        };
    }
    export type infer<S> = S extends Schema<any, infer O> ? O : never;
    export type input<S> = S extends Schema<infer I, any> ? I : never;
}
'''

    private static final String DESK = '''\
import { Singleton } from "java:jakarta.inject";
import { Checked } from "micronaut";
import type * as t from "tiny-schema";
import type { Schema } from "tiny-schema";

export declare const Draft: Schema<
    { title: string; seats?: number | undefined; lines: { sku: string; quantity?: number | undefined }[] },
    { title: string; seats: number; lines: { sku: string; quantity: number }[]; note?: string | undefined }>;
export type Draft = t.infer<typeof Draft>;

export declare const Limit: Schema<string | undefined, number>;

@Singleton
export class Desk {
    find(): Draft {
        throw new Error("not called");
    }

    all(): t.infer<typeof Draft>[] {
        return [];
    }

    sell(@Checked(Draft) draft: Draft): string {
        return draft.title;
    }

    first(@Checked(Limit) limit: number): string {
        return String(limit);
    }

    keep(schema: Schema<string, string>): void {
    }
}
'''

    private static final Map<String, String> SOURCES = ["app/library.d.ts": LIBRARY, "app/desk.ts": DESK]

    void "a type that a package works out of a value is the data the checker makes of it"() {
        given:
        Map<String, Object> seen = buildClassElement(SOURCES, "Desk") { ClassElement element ->
            MethodElement find = element.getEnclosedElement(io.micronaut.inject.ast.ElementQuery.ALL_METHODS.named("find")).get()
            MethodElement all = element.getEnclosedElement(io.micronaut.inject.ast.ElementQuery.ALL_METHODS.named("all")).get()
            ClassElement draft = find.genericReturnType
            ClassElement lines = draft.beanProperties.find { it.name == "lines" }.genericType.firstTypeArgument.get()
            [draft   : draft.name,
             types   : draft.beanProperties.collectEntries { [it.name, it.genericType.name + (it.isNullable() ? "?" : "")] },
             lines   : lines.name,
             ofLines : lines.beanProperties.collectEntries { [it.name, it.genericType.name] },
             inPlace : all.genericReturnType.firstTypeArgument.get().name]
        }

        expect: "the alias is a shape, with the properties of what the schema answers with"
        seen.draft == "app.Draft"
        seen.types == [title: "java.lang.String", seats: "double", lines: "java.util.List", note: "java.lang.String?"]

        and: "an object type inside it is named as one written in place is"
        seen.lines == "app.DraftLines"
        seen.ofLines == [sku: "java.lang.String", quantity: "double"]

        and: "so is the type where a signature names it without an alias"
        seen.inPlace == "app.DeskAllResult"
    }

    void "a parameter that a schema checks is whatever arrives to Java, and says what the schema takes"() {
        given:
        Map<String, Object> seen = buildClassElement(SOURCES, "Desk") { ClassElement element ->
            MethodElement sell = element.getEnclosedElement(io.micronaut.inject.ast.ElementQuery.ALL_METHODS.named("sell")).get()
            MethodElement first = element.getEnclosedElement(io.micronaut.inject.ast.ElementQuery.ALL_METHODS.named("first")).get()
            def draft = sell.parameters[0]
            def limit = first.parameters[0]
            [type       : draft.genericType.name,
             nullable   : draft.isNullable(),
             input      : draft.stringValue(Checked, "input").orElse(null),
             schema     : draft.stringValue(Schema, "implementation").orElse(null),
             limit      : [limit.genericType.name, limit.hasAnnotation(Checked), limit.stringValue(Checked, "input").orElse(null), limit.hasAnnotation(Schema)]]
        }

        expect: "Java hands over what it has, which may be nothing"
        seen.type == "java.lang.Object"
        seen.nullable

        and: "the annotation names the type of what a caller sends, where what has a default may be left out"
        seen.input == "app.DeskSellDraftInput"
        buildClassElement(SOURCES, "DeskSellDraftInput") { ClassElement element ->
            element.beanProperties.collectEntries { [it.name, it.genericType.name + (it.isNullable() ? "?" : "")] }
        } == [title: "java.lang.String", seats: "java.lang.Double?", lines: "java.util.List"]

        and: "a visitor that describes the application is told that type as the schema of the parameter"
        seen.schema == "app.DeskSellDraftInput"

        and: "a schema that takes a text, as one of a query value does, says so"
        seen.limit == ["java.lang.Object", true, "java.lang.String", true]
    }

    void "a type of a package that is no data is an object of JavaScript to Java"() {
        expect:
        buildClassElement(SOURCES, "Desk") { ClassElement element ->
            element.getEnclosedElement(io.micronaut.inject.ast.ElementQuery.ALL_METHODS.named("keep")).get().parameters[0].genericType.name
        } == "java.lang.Object"
    }
}
