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

import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.PropertySource
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.Generated
import io.micronaut.core.annotation.Introspected
import io.micronaut.inject.ast.AnnotationElement
import io.micronaut.inject.ast.AnnotationMemberElement
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.EnumElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import jakarta.inject.Named
import jakarta.inject.Singleton
import spock.lang.PendingFeature

import java.lang.annotation.ElementType
import java.lang.annotation.RetentionPolicy

/**
 * The elements of annotations and of enums, which visitors read.
 */
class AnnotationElementSpec extends AbstractTypeScriptTypeElementSpec {

    private Closure<?> visiting = { }
    private boolean visited

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (element.name == "app.Test") {
                    visiting.call(context)
                    visited = true
                }
            }
        }]
    }

    void "what an annotation of TypeScript says of itself"() {
        when:
        AnnotationElement plain = null
        AnnotationElement inherited = null
        AnnotationElement targeted = null
        visit('''
import { ElementType, Inherited, Repeatable, Retention, RetentionPolicy, Target } from "java:java.lang.annotation";
import { annotation } from "micronaut";

export const Plain = annotation();
export const OfInherited = annotation(Inherited);

@Target([ElementType.TYPE, ElementType.METHOD])
class TargetedListMembers {
    declare value: (typeof Targeted)[];
}
export const TargetedList = annotation(TargetedListMembers);

@Target([ElementType.TYPE, ElementType.METHOD])
@Retention(RetentionPolicy.SOURCE)
@Repeatable(TargetedList)
class TargetedMembers {
}
export const Targeted = annotation(TargetedMembers);
''') { VisitorContext context ->
            plain = annotation(context, "app.Plain")
            inherited = annotation(context, "app.OfInherited")
            targeted = annotation(context, "app.Targeted")

            assert !plain.inherited
            assert inherited.inherited
            assert ((AnnotationElement) inherited.withAnnotationMetadata(inherited.annotationMetadata)).inherited

            assert plain.targets == AnnotationElement.DEFAULT_TARGETS
            assert !plain.repeatableContainer.isPresent()
            assert plain.retentionPolicy == RetentionPolicy.RUNTIME

            [targeted, (AnnotationElement) targeted.withAnnotationMetadata(targeted.annotationMetadata)].each {
                assert it.targets == EnumSet.of(ElementType.TYPE, ElementType.METHOD)
                assert it.repeatableContainer.get() == "app.TargetedList"
                // an annotation of TypeScript is always kept for the run time
                assert it.retentionPolicy == RetentionPolicy.RUNTIME
            }
        }

        then:
        visited
    }

    void "what an annotation of the class path says of itself"() {
        when:
        visit("") { VisitorContext context ->
            assert annotation(context, Introspected.name).targets == EnumSet.of(ElementType.TYPE, ElementType.ANNOTATION_TYPE, ElementType.PACKAGE)
            assert annotation(context, Singleton.name).targets == AnnotationElement.DEFAULT_TARGETS
            assert annotation(context, Property.name).repeatableContainer.get() == PropertySource.name
            assert annotation(context, Singleton.name).repeatableContainer.empty
            assert annotation(context, Generated.name).retentionPolicy == RetentionPolicy.CLASS
            assert annotation(context, Singleton.name).retentionPolicy == RetentionPolicy.RUNTIME
            assert annotation(context, Introspected.name).inherited
            assert !annotation(context, Singleton.name).inherited
            assert members(annotation(context, Named.name)) == [value: Optional.of("")]
            assert members(annotation(context, Singleton.name)) == [:]
            assert members(annotation(context, Property.name)) == [name: Optional.empty(), value: Optional.of(""), defaultValue: Optional.of("")]
            assert annotation(context, Property.name).members*.type*.name == ["java.lang.String"] * 3
        }

        then:
        visited
    }

    void "the members of an annotation of TypeScript"() {
        when:
        visit('''
import { ElementType } from "java:java.lang.annotation";
import { annotation } from "micronaut";
import type { int, JavaClassLiteral } from "micronaut";

export const Marker = annotation();
export const NonBinding = annotation();

class NestedMembers {
    declare value: string;
    flag?: boolean = true;
}
export const Nested = annotation(NestedMembers);

@Marker
class MyAnnMembers {
    declare name: string;
    @NonBinding description?: string = "";
    priority?: int = 5;
    type?: JavaClassLiteral = Object;
    target?: ElementType = ElementType.METHOD;
    tags?: string[] = ["a", "b"];
    nested?: typeof Nested = Nested("n");
    list?: (typeof Nested)[] = [];
}
export const MyAnn = annotation(MyAnnMembers);
''') { VisitorContext context ->
            AnnotationElement element = annotation(context, "app.MyAnn")
            List<AnnotationMemberElement> members = element.members

            assert members*.name == ["name", "description", "priority", "type", "target", "tags", "nested", "list"]
            assert members.every { it instanceof AnnotationMemberElement && it.declaringType.name == "app.MyAnn" }
            assert members[0].type.name == "java.lang.String"
            assert !members[0].isPrimitive() && !members[0].isArray()
            assert members[2].type.name == "int"
            assert members[2].isPrimitive()
            assert members[3].type.name == "java.lang.Class"
            assert members[4].type.name == ElementType.name
            assert members[5].isArray() && members[5].arrayDimensions == 1
            assert members[5].type.isArray() && members[5].type.fromArray().name == "java.lang.String"
            assert members[6].type.name == "app.Nested"

            assert members[0].defaultValue == Optional.empty()
            assert members[1].defaultValue == Optional.of("")
            assert members[2].defaultValue == Optional.of(5)
            assert ((AnnotationClassValue) members[3].defaultValue.get()).name == "java.lang.Object"
            assert members[4].defaultValue == Optional.of("METHOD")
            assert members[5].defaultValue.get() == ["a", "b"] as String[]
            assert ((AnnotationValue) members[6].defaultValue.get()).annotationName == "app.Nested"
            assert ((AnnotationValue) members[6].defaultValue.get()).stringValue().get() == "n"
            assert ((Object[]) members[7].defaultValue.get()).length == 0

            // the annotations of a member are its own
            assert members[1].hasAnnotation("app.NonBinding")
            assert members.count { it.hasAnnotation("app.NonBinding") } == 1
            assert element.hasAnnotation("app.Marker")
            assert members.every { !it.hasAnnotation("app.Marker") }
            members[0].annotate("app.Marker")
            assert members[0].hasAnnotation("app.Marker")
            assert !members[1].hasAnnotation("app.Marker")

            // the type of a nested annotation is an annotation element
            List<AnnotationMemberElement> nested = ((AnnotationElement) members[6].type).members
            assert nested*.name == ["value", "flag"]
            assert nested*.defaultValue == [Optional.empty(), Optional.of(true)]
            assert members[7].type.isArray() && members[7].type instanceof AnnotationElement
            assert ((AnnotationElement) members[7].type.fromArray()).members*.name == ["value", "flag"]
            assert members[6].type.toArray() instanceof AnnotationElement && members[6].type.toArray().isArray()

            // a copy keeps the members, and answers the metadata it was given
            assert ((AnnotationElement) element.withAnnotationMetadata(element.annotationMetadata)).members*.name == members*.name
            AnnotationMemberElement copy = members[1].withAnnotationMetadata(members[1].annotationMetadata)
            assert copy.name == "description" && copy.defaultValue == Optional.of("") && copy.hasAnnotation("app.NonBinding")
            assert !members[1].withAnnotationMetadata(AnnotationMetadata.EMPTY_METADATA).hasAnnotation("app.NonBinding")
            assert members[1].hasAnnotation("app.NonBinding")
        }

        then:
        visited
    }

    @PendingFeature(reason = "The Java type the build writes for an annotation has no documentation, which the element of an annotation is read from")
    void "an annotation of TypeScript and its members have the documentation of their comments"() {
        when:
        Optional<String> ofAnnotation = null
        Optional<String> ofMember = null
        visit('''
import { annotation } from "micronaut";

class NestedMembers {
    /** The value of it. */
    declare value: string;
}
/** The nested annotation. */
export const Nested = annotation(NestedMembers);
''') { VisitorContext context ->
            AnnotationElement element = annotation(context, "app.Nested")
            ofAnnotation = element.getDocumentation(true)
            ofMember = element.members[0].getDocumentation(true)
        }

        then:
        ofAnnotation.get() == "The nested annotation."
        ofMember.get() == "The value of it."
    }

    void "the element of an enum: #kind"() {
        given:
        def seen = buildClassElement("app", source, "MyEnum") { ClassElement element ->
            EnumElement type = (EnumElement) element
            [type.isEnum(), type.values(), type.elements()*.name, type.elements()*.constantValue, type.enumValueOfMethod.empty,
             type.elements().every { it.declaringType.isEnum() && it.type.isEnum() }]
        }

        expect:
        seen == [true, ["SMALL", "EXTRA_LARGE"], ["SMALL", "EXTRA_LARGE"], values, true, true]

        where:
        kind                         | source                                                                                         | values
        "of strings"                 | 'export enum MyEnum { Small = "s", ExtraLarge = "xl" }'                                        | ["s", "xl"]
        "of numbers"                 | 'export enum MyEnum { Small, ExtraLarge = 5 }'                                                 | [0, 5]
    }

    void "the element of an alias of string literals that a method names is that of an enum"() {
        given:
        def seen = buildClassElement("app", '''
export type MyEnum = "small" | "extra-large";

export class Test {
    next(value: MyEnum): MyEnum {
        return value;
    }
}
''', "Test") { ClassElement element ->
            EnumElement type = (EnumElement) element.findMethod("next").get().parameters[0].type
            [type.isEnum(), type.values(), type.elements()*.constantValue, type.enumValueOfMethod.empty]
        }

        expect:
        seen == [true, ["SMALL", "EXTRA_LARGE"], ["small", "extra-large"], true]
    }

    private void visit(String declared, Closure<?> checks) {
        visiting = checks
        buildBeanDefinition("app", "Test", declared + '\nexport class Test {\n}\n')
    }

    private static AnnotationElement annotation(VisitorContext context, String name) {
        return (AnnotationElement) context.getClassElement(name).get()
    }

    private static Map<String, Optional<Object>> members(AnnotationElement element) {
        return element.members.collectEntries { [it.name, it.defaultValue] }
    }
}
