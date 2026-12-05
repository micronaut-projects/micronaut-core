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
import io.micronaut.context.annotation.NonBinding
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationRemapper
import io.micronaut.inject.ast.AnnotationElement
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext


/**
 * The members of qualifiers that do not bind, which every occurrence of a qualifier records.
 */
class NonBindingMemberSpec extends AbstractTypeScriptTypeElementSpec {

    private Collection<TypeElementVisitor> visitors = []
    private List<AnnotationRemapper> remappers = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    @Override
    protected List<AnnotationRemapper> getLocalAnnotationRemappers(String packageName) {
        return remappers
    }

    private static Set<String> nonBinding(AnnotationValue<?> annotation) {
        return annotation.stringValues(AnnotationUtil.NON_BINDING_ATTRIBUTE) as Set
    }

    void "every occurrence of a qualifier records the members that do not bind, also those it leaves out"() {
        given:
        ApplicationContext context = buildContext('''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

@Qualifier
class CylindersMembers {
    declare value: int;
    @NonBinding description?: string;
}
export const Cylinders = annotation(CylindersMembers);

export interface Engine {
    cylinders(): int;
}

@Cylinders(8)
@Singleton
export class V8Engine implements Engine {
    cylinders(): int {
        return 8;
    }
}

@Cylinders(6)
@Singleton
export class V6Engine implements Engine {
    cylinders(): int {
        return 6;
    }
}
''')
        def metadata = getBeanDefinition(context, "app.V8Engine").annotationMetadata
        def written = AnnotationValue.builder("app.Cylinders").value(8).member("description", "eight").build()

        expect: "the annotation lists the member, and so does the stereotype a lookup reads"
        nonBinding(metadata.getAnnotation("app.Cylinders")) == ["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        nonBinding(metadata.getAnnotation(AnnotationUtil.QUALIFIER)) == ["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        AnnotationUtil.resolveNonBindingMembers(metadata) as Set == ["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set

        and: "a lookup that writes the member finds the bean that left it at its default"
        context.getBeanDefinitions(context.classLoader.loadClass("app.Engine"), Qualifiers.byAnnotation(AnnotationMetadata.EMPTY_METADATA, written))*.beanType*.simpleName == ["V8Engine"]

        cleanup:
        context.close()
    }

    void "an annotation that a visitor adds records the members that do not bind"() {
        when:
        def recorded = buildClassElement("app", '''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

@Qualifier
class CylindersMembers {
    declare value: int;
    @NonBinding description?: string;
}
export const Cylinders = annotation(CylindersMembers);

export class Engine {
}
''', "Engine") { ClassElement element ->
            element.annotate("app.Cylinders") { it.value(6) }
            [nonBinding(element.getAnnotation("app.Cylinders")), nonBinding(element.getAnnotation(AnnotationUtil.QUALIFIER))]
        }

        then:
        recorded == [["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set] * 2
    }

    private static final Map<String, String> MUTUAL = [
        "app/left.ts"  : '''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";
import { Right } from "./right";

@Qualifier
class LeftMembers {
    @Right(0)
    declare value: int;
    @NonBinding
    @Right(0)
    note?: string;
}
export const Left = annotation(LeftMembers);
''',
        "app/right.ts" : '''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";
import { Left } from "./left";

@Qualifier
class RightMembers {
    @Left(0)
    declare value: int;
    @NonBinding
    @Left(0)
    note?: string;
}
export const Right = annotation(RightMembers);
''',
        "app/engine.ts": '''
import { Singleton } from "java:jakarta.inject";
import { Left } from "./left";
import { Right } from "./right";

@Left(1)
@Right(2)
@Singleton
export class Engine {
}
''']

    void "two annotations whose members are annotated with each other"() {
        given:
        BeanDefinition definition = buildBeanDefinition(MUTUAL, "app.Engine")

        expect:
        nonBinding(definition.getAnnotation("app.Left")) == ["note", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        nonBinding(definition.getAnnotation("app.Right")) == ["note", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
    }

    void "a remapper that reads the members of two annotations annotated with each other"() {
        given:
        int read = 0
        remappers = [new AnnotationRemapper() {
            @Override
            String getPackageName() {
                return ALL_PACKAGES
            }

            @Override
            List<AnnotationValue<?>> remap(AnnotationValue<?> annotation, VisitorContext visitorContext) {
                if (annotation.annotationName.startsWith("app.")) {
                    visitorContext.getClassElement(annotation.annotationName).ifPresent { ClassElement type ->
                        (type instanceof AnnotationElement ? type.members : type.methods).each {
                            it.annotationMetadata.annotationNames
                            read++
                        }
                    }
                }
                return [annotation]
            }
        }]
        BeanDefinition definition = buildBeanDefinition(MUTUAL, "app.Engine")

        expect:
        read > 0
        definition.hasAnnotation("app.Left")
        definition.intValue("app.Left", "value").asInt == 1
        definition.intValue("app.Right", "value").asInt == 2
    }

    void "a member that a visitor marks as not binding is recorded on the occurrences read afterwards"() {
        given:
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void start(VisitorContext visitorContext) {
                visitorContext.getClassElement("app.MyQualifier").ifPresent { type ->
                    (type as AnnotationElement).members.find { it.name == "member" }.annotate(NonBinding)
                }
            }
        }]
        def metadata = buildBeanDefinition("app", "Qualified", '''
import { Qualifier, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

@Qualifier
class MyQualifierMembers {
    member?: string;
    bound?: int = 0;
}
export const MyQualifier = annotation(MyQualifierMembers);

@MyQualifier({ member: "x" })
@Singleton
export class Qualified {
}
''').annotationMetadata

        expect:
        nonBinding(metadata.getAnnotation("app.MyQualifier")) == ["member", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        nonBinding(metadata.getAnnotation(AnnotationUtil.QUALIFIER)) == ["member", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
    }

    void "the members that do not bind of one qualifier of a bean do not reach another qualifier of it"() {
        given:
        ApplicationContext context = buildContext('''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Inject, Qualifier, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

@Qualifier
class CylindersMembers {
    declare value: int;
}
export const Cylinders = annotation(CylindersMembers);

@Qualifier
class SeriesMembers {
    @NonBinding declare value: int;
}
export const Series = annotation(SeriesMembers);

export interface Engine {
    start(): string;
}

@Cylinders(8)
@Series(10)
@Singleton
export class V8Engine implements Engine {
    start(): string {
        return "V8";
    }
}

@Singleton
export class Holder {
    @Inject @Cylinders(6) six!: Engine;
    @Inject @Cylinders(8) eight!: Engine;
}
''')
        Class<?> engine = context.classLoader.loadClass("app.Engine")
        def holder = getBeanDefinition(context, "app.Holder")
        def six = holder.injectedFields.find { it.name == "six" }.annotationMetadata
        def eight = holder.injectedFields.find { it.name == "eight" }.annotationMetadata
        def found = { String name, int value ->
            context.getBeanDefinitions(engine, Qualifiers.byAnnotation(AnnotationMetadata.EMPTY_METADATA, AnnotationValue.builder(name).value(value).build()))*.beanType*.simpleName
        }

        expect: "the cylinders are compared although the series is not"
        context.getBeanDefinitions(engine, Qualifiers.byAnnotation(eight, "app.Cylinders"))*.beanType*.simpleName == ["V8Engine"]
        context.getBeanDefinitions(engine, Qualifiers.byAnnotation(six, "app.Cylinders")).isEmpty()
        found("app.Cylinders", 8) == ["V8Engine"]
        found("app.Cylinders", 6) == []
        found("app.Series", 3) == ["V8Engine"]

        cleanup:
        context.close()
    }
}
