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
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.PropertyElement
import io.micronaut.inject.ast.PropertyElementQuery
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import jakarta.validation.constraints.NotBlank
import spock.lang.PendingFeature

/**
 * The properties of a TypeScript class as elements, and what is said of null in a source: the counterpart of the Java
 * and Python {@code PropertyElementSpec} and {@code NullableElementSpec}, and of the Java {@code InheritanceVisitorSpec}.
 */
class PropertyElementSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String INTROSPECTED = Introspected.name

    void "the fields of a data class are its properties, read and written through the accessors of its Java type"() {
        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { NotBlank } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@Introspected
export class Book {
    @NotBlank
    title = "";
    active = false;
    maybe: boolean | null = null;
    readonly slug: string;
    private hidden = "";
    protected guarded = "";
    static shared = "";
    #secret = "";

    constructor(@NotBlank readonly author: string, public pages: int) {
        this.slug = this.title + this.#secret;
    }

    get summary(): string {
        return this.title;
    }

    describe(): string {
        return this.hidden + this.guarded;
    }
}
''', "Book") { ClassElement book ->
            Map<String, PropertyElement> properties = book.beanProperties.collectEntries { [it.name, it] }
            assert properties.keySet() as List == ["title", "active", "maybe", "slug", "author", "pages"]

            assert properties.title.type.name == "java.lang.String"
            assert properties.title.field.get().name == "title"
            assert properties.title.field.get().isProtected()
            assert properties.title.readMethod.get().name == "getTitle"
            assert properties.title.readMethod.get().returnType.name == "java.lang.String"
            assert properties.title.writeMethod.get().name == "setTitle"
            assert properties.title.writeMethod.get().parameters*.type*.name == ["java.lang.String"]
            assert properties.title.readType.get().name == "java.lang.String"
            assert properties.title.writeType.get().name == "java.lang.String"
            assert properties.title.readAccessKind == PropertyElement.AccessKind.METHOD
            assert properties.title.writeAccessKind == PropertyElement.AccessKind.METHOD
            assert !properties.title.isReadOnly()
            assert !properties.title.isWriteOnly()
            assert properties.title.hasAnnotation(NotBlank)

            assert properties.active.readMethod.get().name == "isActive"
            assert properties.active.type.name == "boolean"
            assert properties.maybe.readMethod.get().name == "getMaybe"
            assert properties.maybe.type.name == "java.lang.Boolean"

            assert properties.slug.isReadOnly()
            assert properties.slug.writeMethod.isEmpty()
            assert properties.author.isReadOnly()
            assert properties.author.hasAnnotation(NotBlank)
            assert properties.pages.type.name == "int"
            assert !properties.pages.isReadOnly()

            assert book.getBeanProperties(PropertyElementQuery.of(book).includes(["title", "slug"] as Set))*.name == ["title", "slug"]
            assert book.getBeanProperties(PropertyElementQuery.of(book).excludes(["title", "slug"] as Set))*.name == ["active", "maybe", "author", "pages"]
            assert book.syntheticBeanProperties*.name == properties.keySet() as List
            true
        }
    }

    void "a class whose objects are not data keeps its fields and accessors in JavaScript: it has no properties"() {
        expect: "Java calls an accessor as a method"
        buildClassElement("app", '''
import { Controller, Get } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";

@Controller("/test")
export class TestController {
    private age: int = 0;
    open = "";

    @Get("/age")
    getAge(): int {
        return this.age;
    }

    get name(): string {
        return this.open;
    }

    set name(name: string) {
        this.open = name;
    }
}
''', "TestController") { ClassElement controller ->
            assert controller.beanProperties.empty
            assert controller.methods*.name as Set == ["getAge", "getName", "setName"] as Set
            assert controller.getEnclosedElements(ElementQuery.ALL_FIELDS).empty
            true
        }
    }

    void "a property of a type variable has the bound of the variable"() {
        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";

export interface Text {
    text(): string;
}

@Introspected
export class Labelled<T extends Text> {
    constructor(public label: T, readonly all: T[]) {
    }
}

@Introspected
export class Open<T> {
    constructor(public label: T) {
    }
}
''', "Labelled") { ClassElement labelled ->
            def label = labelled.beanProperties.find { it.name == "label" }
            assert label.type.name == "app.Text"
            assert label.genericType instanceof GenericPlaceholderElement
            assert label.genericType.variableName == "T"
            assert !label.isReadOnly()
            def all = labelled.beanProperties.find { it.name == "all" }
            assert all.type.name == "java.util.List"
            assert all.genericType.firstTypeArgument.get() instanceof GenericPlaceholderElement
            assert all.genericType.firstTypeArgument.get().name == "app.Text"
            true
        }
    }

    void "the properties of a type that is named with arguments have the types it is given"() {
        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Controller, Put } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";

@Introspected
export class Response<T> {
    constructor(readonly result: T) {
    }
}

@Introspected
export class Holder {
    constructor(readonly age: Response<int>) {
    }
}

@Controller("/test")
export class TestController {
    @Put("/")
    update(): Response<int> {
        return new Response(3);
    }

    holder(): Holder {
        return new Holder(this.update());
    }
}
''', "TestController") { ClassElement controller ->
            ClassElement returned = controller.findMethod("update").get().returnType
            assert returned.name == "app.Response"
            assert returned.typeArguments.values()*.name == ["java.lang.Integer"]
            assert returned.beanProperties*.name == ["result"]
            assert returned.beanProperties[0].type.name == "java.lang.Integer"
            def age = controller.findMethod("holder").get().returnType.beanProperties[0]
            assert age.name == "age"
            assert age.isReadOnly()
            assert age.type.name == "app.Response"
            assert age.type.firstTypeArgument.get().name == "java.lang.Integer"
            assert age.genericType.beanProperties[0].genericType.name == "java.lang.Integer"
            true
        }
    }

    void "a type that is a data class has its annotations wherever a property names it"() {
        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";

@Introspected
export class Parameters {
    width = 0;
}

@Introspected
export class Dto {
    parameters: Parameters | null = null;
    all: Parameters[] = [];
}

@Controller
export class TestController {
    @Post("/path")
    process(@Body dto: Dto): void {
    }
}
''', "TestController") { ClassElement controller ->
            PropertyElement property = controller.findMethod("process").get().parameters[0].type.beanProperties.find { it.name == "parameters" }
            def annotated = { ClassElement type -> type.hasAnnotation(INTROSPECTED) }
            assert annotated(property.type)
            assert annotated(property.genericType)
            assert annotated(property.field.get().type)
            assert annotated(property.field.get().genericType)
            assert annotated(property.readMethod.get().returnType)
            assert annotated(property.writeMethod.get().parameters[0].type)
            assert annotated(property.readType.get())
            assert annotated(property.writeType.get())
            PropertyElement all = controller.findMethod("process").get().parameters[0].type.beanProperties.find { it.name == "all" }
            assert annotated(all.type.firstTypeArgument.get())
            true
        }
    }

    void "an inherited property is declared by the class that declares it, and owned by the one it is read through"() {
        given:
        List<String> visitedMethods = []
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                visitedMethods << element.owningType.simpleName + "." + element.name
            }
        }]

        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class Entity {
    version: int = 0;

    constructor(readonly id: string) {
    }

    key(): string {
        return this.id;
    }
}

@Introspected
export class Person extends Entity {
    nick = "";

    constructor(id: string, readonly name: string) {
        super(id);
    }
}

@Introspected
export class Named extends Person {
    override nick: "a" | "b" = "a";
}
''', "Person") { ClassElement person ->
            Map<String, PropertyElement> properties = person.beanProperties.collectEntries { [it.name, it] }
            assert properties.keySet() as List == ["version", "id", "nick", "name"]
            assert properties.collectEntries { [it.key, it.value.declaringType.name] } ==
                [version: "app.Entity", id: "app.Entity", nick: "app.Person", name: "app.Person"]
            assert properties.values()*.owningType*.name.unique() == ["app.Person"]
            true
        }

        and: "the accessors the build adds to the Java type are no methods of the source: a visitor sees the methods that were written"
        visitedMethods as Set == ["Entity.key", "Person.key", "Named.key"] as Set
    }

    void "a property a class declares again is that class's"() {
        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Named } from "java:jakarta.inject";

@Introspected
export class Base {
    @Named("base")
    label = "";
    other = "";
}

@Introspected
export class Special extends Base {
    @Named("special")
    override label = "special";
}
''', "Special") { ClassElement special ->
            Map<String, PropertyElement> properties = special.beanProperties.collectEntries { [it.name, it] }
            assert properties.keySet() as Set == ["label", "other"] as Set
            assert properties.label.declaringType.name == "app.Special"
            assert properties.label.stringValue("jakarta.inject.Named").get() == "special"
            assert properties.other.declaringType.name == "app.Base"
            true
        }
    }

    void "a shape has its members as properties, those of the interfaces it extends included"() {
        expect:
        buildClassElement("app", '''
export interface Identified {
    id: string;
}

export interface HealthResult extends Identified {
    readonly name: string;
    status: unknown;
    details?: object;
}

export class Health {
    check(): HealthResult {
        return { id: "1", name: "disk", status: "UP" };
    }
}
''', "Health") { ClassElement health ->
            List<PropertyElement> properties = health.findMethod("check").get().returnType.beanProperties
            assert properties*.name == ["id", "name", "status", "details"]
            assert properties.find { it.name == "name" }.type.name == "java.lang.String"
            assert properties.find { it.name == "name" }.isReadOnly()
            assert !properties.find { it.name == "id" }.isReadOnly()
            assert properties.find { it.name == "status" }.type.name == "java.lang.Object"
            assert properties.find { it.name == "details" }.isNullable()
            true
        }
    }

    void "the names Jackson gives a property are those of its introspection"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Named", '''
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Named {
    @JsonProperty("renamed_value")
    renamed = "";
    @JsonProperty("default")
    isDefault = false;
    @JsonProperty("CACertChain")
    cACertChain = "";

    constructor(@JsonProperty("display_name") readonly displayName: string) {
    }

    @JsonProperty("sum")
    get total(): string {
        return this.renamed;
    }
}
''')

        expect:
        introspection.beanProperties.collectEntries { [it.name, it.stringValue(JsonProperty).orElse(null)] } ==
            [renamed: "renamed_value", isDefault: "default", cACertChain: "CACertChain", displayName: "display_name", total: "sum"]
        introspection.beanProperties.every { it.stringValue(Introspected.Property, "name").get() == it.stringValue(JsonProperty).get() }
        introspection.getProperty("total").get().isReadOnly()
        introspection.constructorArguments[0].annotationMetadata.stringValue(JsonProperty).get() == "display_name"

        when:
        def bean = introspection.instantiate("x")
        introspection.getRequiredProperty("isDefault", boolean).set(bean, true)
        introspection.getRequiredProperty("cACertChain", String).set(bean, "chain")

        then:
        introspection.getRequiredProperty("isDefault", boolean).get(bean)
        introspection.getRequiredProperty("cACertChain", String).get(bean) == "chain"
    }

    @PendingFeature(reason = "Sourcegen reads the dollar sign of the name of a variable as one of its own placeholders: IllegalArgumentException")
    void "a property whose name starts with a dollar sign"() {
        expect:
        buildBeanIntrospection("app", "Reference", '''
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Reference {
    @JsonProperty("$ref")
    $ref = "";
}
''').getRequiredProperty('$ref', String).stringValue(Introspected.Property, "name").get() == '$ref'
    }

    @PendingFeature(reason = "The properties of a data class are its fields with both accessors, whatever an annotation says of their access")
    void "the access Jackson gives a property is that of its introspection"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Account", '''
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Account {
    @JsonProperty({ access: JsonProperty.Access.READ_ONLY })
    readOnly = "";
    @JsonProperty({ access: JsonProperty.Access.WRITE_ONLY })
    writeOnly = "";
}
''')

        expect:
        introspection.getProperty("readOnly").get().isReadOnly()
        introspection.getProperty("writeOnly").get().isWriteOnly()
    }

    void "a value is nullable where its type includes null or undefined, and says nothing otherwise"() {
        expect:
        buildClassElement("app", '''
import type { List } from "java:java.util";
import { Inject } from "java:jakarta.inject";
import type { ConversionService } from "java:io.micronaut.core.convert";

export class Plain {
}

export class Test {
    @Inject
    maybe: ConversionService | null = null;
    @Inject
    always!: ConversionService;

    static emptyToNull(x: string): string | null {
        return x.length === 0 ? null : x;
    }

    static nullToEmpty(x: string | undefined): string {
        return x ?? "";
    }

    optional(x?: string): void {
    }

    defaulted(x = "a"): void {
    }

    first<T>(list: T[]): T | null {
        return list.length === 0 ? null : list[0];
    }

    firstOr<T>(list: T[], other: T): T {
        return list.length === 0 ? other : list[0];
    }

    list(): List<string | null> | null {
        return null;
    }

    array(): (string | null)[] {
        return [];
    }

    plains(): (Plain | null)[] {
        return [];
    }

    variables<T>(list: T[]): (T | null)[] {
        return list;
    }

    plain(x: Plain | null): Plain | null {
        return x;
    }
}
''', "Test") { ClassElement test ->
            def state = { it.isNullable() ? "nullable" : it.isNonNull() ? "nonnull" : "" }
            def method = { String name -> test.findMethod(name).get() }

            assert state(method("emptyToNull")) == "nullable"
            assert state(method("emptyToNull").returnType) == "nullable"
            assert state(method("emptyToNull").genericReturnType) == "nullable"
            assert state(method("emptyToNull").parameters[0]) == ""

            assert state(method("nullToEmpty")) == ""
            assert state(method("nullToEmpty").returnType) == ""
            assert state(method("nullToEmpty").parameters[0]) == "nullable"
            assert state(method("nullToEmpty").parameters[0].type) == "nullable"
            assert state(method("optional").parameters[0]) == "nullable"
            assert method("defaulted").parameters.length == 1

            assert state(method("first")) == "nullable"
            assert state(method("first").genericReturnType) == "nullable"
            assert state(method("firstOr")) == ""
            assert state(method("firstOr").genericReturnType) == ""

            assert state(method("plain")) == "nullable"
            assert state(method("plain").returnType) == "nullable"
            assert state(method("plain").parameters[0]) == "nullable"
            assert state(method("plain").parameters[0].type) == "nullable"

            assert state(test.findField("maybe").get()) == "nullable"
            assert state(test.findField("maybe").get().type) == "nullable"
            assert state(test.findField("maybe").get().genericType) == "nullable"
            assert state(test.findField("always").get()) == ""
            assert !test.findField("always").get().type.isNullable()

            assert state(method("list")) == "nullable"
            assert state(method("list").genericReturnType.firstTypeArgument.get()) == "nullable"
            assert state(method("array")) == ""
            assert state(method("array").genericReturnType.firstTypeArgument.get()) == "nullable"
            assert state(method("plains").genericReturnType.firstTypeArgument.get()) == "nullable"
            assert state(method("variables").genericReturnType.firstTypeArgument.get()) == "nullable"
            true
        }
    }

    void "a property is nullable where its type includes null or undefined, and so is its type"() {
        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Named {
    note: string | null = null;
    plain = "";
    other: Named | undefined = undefined;

    constructor(readonly name: string, readonly nick?: string) {
    }
}
''', "Named") { ClassElement named ->
            Map<String, PropertyElement> properties = named.beanProperties.collectEntries { [it.name, it] }
            ["note", "other", "nick"].each { name ->
                assert properties[name].isNullable()
                assert !properties[name].isNonNull()
                assert properties[name].type.isNullable()
                assert properties[name].genericType.isNullable()
                assert properties[name].readMethod.get().returnType.isNullable()
                assert properties[name].field.get().isNullable()
            }
            ["plain", "name"].each { name ->
                assert !properties[name].isNullable()
                assert !properties[name].type.isNullable()
                assert !properties[name].genericType.isNullable()
            }
            true
        }
    }

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }
}
