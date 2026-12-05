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

import io.micronaut.aop.Introduction
import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import spock.lang.PendingFeature

/**
 * What a visitor adds to and takes from the elements of a TypeScript source, and who sees it: the counterpart of the
 * Java {@code ElementAnnotateSpec}, of the specifications of the mutation of inherited members, and of those of
 * {@code @Introspected} added by a visitor.
 */
class ElementMutationSpec extends AbstractTypeScriptTypeElementSpec {

    private Collection<TypeElementVisitor> visitors = []
    private Map<String, AnnotationMapper> mappers = [:]

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mappers[annotationName] == null ? [] : [mappers[annotationName]]
    }

    void "what a visitor adds to a class, its methods and their parameters is part of the definition"() {
        given:
        visitors = [new AnnotatingVisitor()]
        BeanDefinition definition = buildBeanDefinition("app", "Listener", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { bytes, int } from "micronaut";

@Singleton
export class Listener {
    @Executable
    receive(text: string): void {
    }

    @Executable
    receiveBytes(bytes: bytes): bytes {
        return bytes;
    }

    @Executable
    receiveInt(count: int): int {
        return count;
    }
}
''')
        def receive = definition.getRequiredMethod("receive", String)

        expect:
        definition.stringValue("test.Added", "foo").get() == "app.Listener"
        receive.stringValue("test.Added", "foo").get() == "receive"
        receive.arguments[0].annotationMetadata.stringValue("test.Added", "foo").get() == "text"

        and: "also where a type of the method is an array of a primitive, or a primitive"
        definition.getRequiredMethod("receiveBytes", byte[]).arguments[0].annotationMetadata.stringValue("test.Added", "foo").get() == "bytes"
        definition.getRequiredMethod("receiveInt", int).arguments[0].annotationMetadata.stringValue("test.Added", "foo").get() == "count"
    }

    void "what a visitor adds to a type introduction advice implements is part of the definition"() {
        given:
        visitors = [new AnnotatingVisitor()]
        BeanDefinition definition = buildIntroducedBeanDefinition("app", "Store", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introduction } from "java:io.micronaut.aop";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import { Singleton } from "java:jakarta.inject";
import { annotation, provided } from "micronaut";
import type { int } from "micronaut";

export const Stub = annotation(Introduction);

@Stub
@Singleton
export abstract class Store {
    @Executable
    save(@NotBlank name: string, @Min(1) age: int): void {
        return provided();
    }

    @Executable
    saveTwo(name: string): void {
        return provided();
    }
}
''')

        expect:
        !definition.isAbstract()
        definition.hasAnnotation("test.Introduced")
        definition.getRequiredMethod("save", String, int).hasAnnotation("test.Added")
        definition.getRequiredMethod("saveTwo", String).hasAnnotation("test.Added")
    }

    void "what a visitor adds to the properties of a class is part of the introspection"() {
        given:
        visitors = [new AnnotatingVisitor()]
        BeanIntrospection introspection = buildBeanIntrospection("app", "Book", '''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Book {
    note = "";

    constructor(readonly title: string) {
    }
}
''')

        expect:
        introspection.beanProperties.collectEntries { [it.name, it.stringValue("test.Added", "foo").get()] } == [note: "note", title: "title"]
        introspection.stringValue("test.Added", "foo").get() == "app.Book"
    }

    void "a class that an annotation or the mapper of one marks as introspected is data"() {
        given:
        BeanIntrospection data = buildBeanIntrospection("app", "Book", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";

export const Model = annotation(Introspected);

@Model
export class Book {
    constructor(readonly title: string) {
    }
}
''')

        expect:
        data.propertyNames as List == ["title"]
        data.hasStereotype(Introspected)

        when:
        mappers["jakarta.inject.Named"] = new NamedAnnotationMapper() {
            @Override
            String getName() {
                return "jakarta.inject.Named"
            }

            @Override
            List<AnnotationValue<?>> map(AnnotationValue annotation, VisitorContext visitorContext) {
                return [AnnotationValue.builder(Introspected).build()]
            }
        }
        BeanIntrospection mapped = buildBeanIntrospection("app", "Mapped", '''
import { Named } from "java:jakarta.inject";

@Named("mapped")
export class Mapped {
    title = "";
}
''')

        then:
        mapped.propertyNames as List == ["title"]
        mapped.hasAnnotation(Introspected)
    }

    @PendingFeature(reason = "A visitor runs once the Java type of the class is written, which keeps the values of data alone")
    void "a class that a visitor marks as introspected has its properties"() {
        given:
        visitors = [visiting { ClassElement element -> element.annotate(Introspected) }]

        expect:
        buildBeanIntrospection("app", "Plain", '''
export class Plain {
    title = "";

    constructor(readonly name: string) {
    }
}
''').propertyNames as Set == ["title", "name"] as Set
    }

    void "what a visitor does to an inherited parameter and field through the declaring class is seen through a class that extends it"() {
        given:
        Map<String, Object> seen = [:]
        visitors = [visiting { ClassElement element ->
            if (element.simpleName == "Base") {
                seen.order = (seen.order ?: []) + "Base"
                def parameter = element.getEnclosedElement(ElementQuery.ALL_METHODS.named("inherited")).get().parameters[0]
                parameter.removeAnnotation("app.Marker")
                parameter.annotate("app.Added")
                def field = element.getEnclosedElement(ElementQuery.ALL_FIELDS.named("converter")).get()
                field.removeAnnotation("app.Marker")
                field.annotate("app.Added")
            }
        }, visiting { ClassElement element ->
            if (element.simpleName == "Sub") {
                def method = element.getEnclosedElement(ElementQuery.ALL_METHODS.named("inherited")).get()
                def field = element.getEnclosedElement(ElementQuery.ALL_FIELDS.named("converter")).get()
                seen.order = (seen.order ?: []) + "Sub"
                seen.parameterOwner = method.owningType.name
                seen.fieldOwner = field.owningType.name
                seen.parameter = method.parameters[0].annotationNames
                seen.field = field.annotationNames
            }
        }]
        BeanDefinition definition = buildBeanDefinition("app", "Sub", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { ConversionService } from "java:io.micronaut.core.convert";
import { annotation } from "micronaut";

export const Marker = annotation();
export const Added = annotation();

export abstract class Base {
    @Inject
    @Marker
    protected converter!: ConversionService;

    @Executable
    inherited(@Marker text: string): void {
    }
}

@Singleton
export class Sub extends Base {
}
''')

        expect: "the members were read through Sub"
        seen.order == ["Base", "Sub"]
        seen.parameterOwner == "app.Sub"
        seen.fieldOwner == "app.Sub"
        seen.parameter.contains("app.Added")
        !seen.parameter.contains("app.Marker")
        seen.field.contains("app.Added")
        !seen.field.contains("app.Marker")

        and: "the definition of Sub has what Base was given"
        def argument = definition.findPossibleMethods("inherited").findAny().get().arguments[0]
        argument.annotationMetadata.hasAnnotation("app.Added")
        !argument.annotationMetadata.hasAnnotation("app.Marker")
        definition.injectedFields*.name == ["converter"]
        definition.injectedFields[0].asArgument().annotationMetadata.hasAnnotation("app.Added")
        !definition.injectedFields[0].asArgument().annotationMetadata.hasAnnotation("app.Marker")
    }

    void "what a visitor does to inherited members through one class is not seen through another, nor through the declaring class"() {
        given:
        Map<String, Object> seen = [:]
        ClassElement base = null
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (element.simpleName == "Base") {
                    base = element
                }
                if (element.simpleName == "First") {
                    def field = element.getEnclosedElement(ElementQuery.ALL_FIELDS.named("converter")).get()
                    def method = element.getEnclosedElement(ElementQuery.ALL_METHODS.named("setBars")).get()
                    seen.owners = [field.owningType.name, method.owningType.name]
                    field.annotate("app.Marked")
                    method.parameters[0].annotate("app.Marked")
                }
            }

            @Override
            void finish(VisitorContext context) {
                seen.baseField = base.getEnclosedElement(ElementQuery.ALL_FIELDS.named("converter")).get().annotationNames
                seen.baseParameter = base.getEnclosedElement(ElementQuery.ALL_METHODS.named("setBars")).get().parameters[0].annotationNames
            }
        }]
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", '''
import { Inject, Singleton } from "java:jakarta.inject";
import type { ConversionService } from "java:io.micronaut.core.convert";
import { annotation } from "micronaut";

export const Marked = annotation();

@Singleton
export class Bar {
}

export abstract class Base {
    @Inject
    protected converter!: ConversionService;

    @Inject
    setBars(bars: Bar[]): void {
    }
}

@Singleton
export class First extends Base {
}

@Singleton
export class Second extends Base {
}
''')
        BeanDefinition first = definitions['$First$Definition']
        BeanDefinition second = definitions['$Second$Definition']

        expect:
        seen.owners == ["app.First", "app.First"]
        [first, second]*.injectedFields*.name == [["converter"], ["converter"]]
        first.injectedFields[0].annotationMetadata.hasAnnotation("app.Marked")
        first.injectedMethods.find { it.name == "setBars" }.arguments[0].annotationMetadata.hasAnnotation("app.Marked")
        !second.injectedFields[0].annotationMetadata.hasAnnotation("app.Marked")
        !second.injectedMethods.find { it.name == "setBars" }.arguments[0].annotationMetadata.hasAnnotation("app.Marked")
        !seen.baseField.contains("app.Marked")
        !seen.baseParameter.contains("app.Marked")
    }

    void "a property annotated through a class is not annotated through a class that extends it"() {
        given:
        Map<String, List<String>> properties = [:]
        Map<String, List<String>> fields = [:]
        List<ClassElement> elements = []
        visitors = [visiting { ClassElement element ->
            Set<String> ignored = element.stringValues("app.IgnoreProps") as Set
            element.beanProperties.findAll { it.name in ignored }.each { it.annotate("app.Ignored") }
        }, new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (element.hasAnnotation("app.IgnoreProps")) {
                    elements << element
                }
            }

            @Override
            void finish(VisitorContext context) {
                elements.each { ClassElement element ->
                    properties[element.simpleName] = element.beanProperties.findAll { it.hasAnnotation("app.Ignored") }*.name.sort()
                    fields[element.simpleName] = element.getEnclosedElements(ElementQuery.ALL_FIELDS).findAll { it.hasAnnotation("app.Ignored") }*.name.sort()
                }
            }
        }]
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";

export const IgnoreProps = annotation<{ value: string[] }>();
export const Ignored = annotation();

@Introspected
@IgnoreProps(["f2"])
export class C {
    f1 = "";
    f2 = "";
}

@IgnoreProps(["a2"])
export class B extends C {
    a1 = "";
    a2 = "";
}

@IgnoreProps(["p2"])
export class A extends B {
    p1 = "";
    p2 = "";
}
''', "A") { it }

        expect:
        properties == [C: ["f2"], B: ["a2"], A: ["p2"]]
        fields == [C: ["f2"], B: ["a2"], A: ["p2"]]
    }

    private static TypeElementVisitor<Object, Object> visiting(Closure<?> visit) {
        return new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                visit.call(element)
            }
        }
    }

    static class AnnotatingVisitor implements TypeElementVisitor<Object, Object> {

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            if (element.hasStereotype(Introduction)) {
                element.annotate("test.Introduced")
            } else {
                element.annotate("test.Added") { it.member("foo", element.name) }
            }
            if (element.hasStereotype(Introspected)) {
                element.beanProperties.each { property -> property.annotate("test.Added") { it.member("foo", property.name) } }
            }
        }

        @Override
        void visitMethod(MethodElement element, VisitorContext context) {
            element.annotate("test.Added") { it.member("foo", element.name) }
            element.parameters.each { parameter -> parameter.annotate("test.Added") { it.member("foo", parameter.name) } }
        }
    }
}
