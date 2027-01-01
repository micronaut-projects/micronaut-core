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

import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ConstructorElement
import io.micronaut.inject.ast.Element
import io.micronaut.inject.ast.EnumConstantElement
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.processing.ProcessingException
import io.micronaut.inject.visitor.TypeElementQuery
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

/**
 * What a type element visitor is handed of a TypeScript source, and what becomes of one that fails: the counterpart
 * of the Java and Python {@code CustomVisitorSpec} and {@code TypeElementQuerySpec}, and of the failures of the rounds.
 */
class TypeElementVisitorSpec extends AbstractTypeScriptTypeElementSpec {

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    private static String shop(String decorators) {
        return """
import { Generated } from "java:io.micronaut.core.annotation";
import { Controller, Get, Post } from "java:io.micronaut.http.annotation";
import { Inject, Named, Singleton } from "java:jakarta.inject";
import type { ConversionService } from "java:io.micronaut.core.convert";

$decorators
export class Shop {
    @Inject
    private injected!: ConversionService;
    protected plain = "";
    open = "";

    constructor(service: ConversionService) {
    }

    @Inject
    setter(service: ConversionService): void {
    }

    @Get("/all")
    all(name: string): string {
        return name;
    }

    @Post("/make")
    make(): string {
        return "";
    }
}
"""
    }

    void "a visitor is handed the classes, the methods and the fields that carry the annotations it names"() {
        given:
        def controllerGet = new RecordingVisitor(Controller.name, Get.name)
        def controllerAll = new RecordingVisitor(Controller.name, Object.name)
        def anyGet = new RecordingVisitor(Object.name, Get.name)
        def anyInject = new RecordingVisitor(Object.name, AnnotationUtil.INJECT)
        visitors = [controllerGet, controllerAll, anyGet, anyInject]

        when: "the class is a controller"
        buildBeanDefinition("app", "Shop", shop('@Controller("/shop")')) != null

        then: "a field that is not injected is kept in JavaScript, so it is no member to Java"
        controllerGet.visited == ["app.Shop", "all"]
        controllerAll.visited as Set == ["app.Shop", "<init>", "injected", "setter", "all", "make"] as Set
        anyGet.visited == ["app.Shop", "all"]
        anyInject.visited as Set == ["app.Shop", "injected", "setter"] as Set

        when: "it is none"
        buildBeanDefinition("app", "Shop", shop("@Singleton")) != null

        then:
        controllerGet.visited == []
        controllerAll.visited == []
        anyGet.visited == ["app.Shop", "all"]
        anyInject.visited as Set == ["app.Shop", "injected", "setter"] as Set

        when: "it is marked as generated"
        buildBeanDefinition("app", "Shop", shop('@Generated\n@Controller("/shop")'))

        then: "no visitor sees it"
        [controllerGet, controllerAll, anyGet, anyInject].every { it.visited == [] }
    }

    void "the query of a visitor says which members it is handed"() {
        given:
        def visitor = new RecordingVisitor(Object.name, Object.name)
        visitor.elementQuery = query
        visitors = [visitor]

        when:
        buildBeanDefinition("app", "Target", '''
import { Executable, Prototype } from "java:io.micronaut.context.annotation";
import { Inject } from "java:jakarta.inject";
import type { ConversionService } from "java:io.micronaut.core.convert";

@Prototype
export class Target {
    @Inject
    first!: ConversionService;
    @Inject
    second!: ConversionService;

    constructor(service: ConversionService) {
    }

    @Executable
    one(): string {
        return "";
    }

    two(): string {
        return "";
    }

    static three(): string {
        return "";
    }
}
''')

        then:
        visitor.visited == ["app.Target"] + expected

        where:
        query                                                                     || expected
        TypeElementQuery.DEFAULT                                                  || ["<init>", "first", "second", "one", "two", "three"]
        TypeElementQuery.DEFAULT.excludeAll().includeFields()                     || ["first", "second"]
        TypeElementQuery.DEFAULT.excludeAll().includeMethods()                    || ["one", "two", "three"]
        TypeElementQuery.DEFAULT.excludeAll().includeConstructors()               || ["<init>"]
        TypeElementQuery.DEFAULT.excludeAll().includeMethods().includeFields()    || ["first", "second", "one", "two", "three"]
        TypeElementQuery.onlyClass()                                              || []
        TypeElementQuery.onlyMethods()                                            || ["one", "two", "three"]
    }

    void "a data class hands a visitor its fields, its methods and the constructor of each overload"() {
        given:
        def visitor = new RecordingVisitor(Object.name, Object.name)
        visitors = [visitor]

        when:
        buildBeanIntrospection("app", "Book", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class Book {
    private hidden = "";

    constructor(title: string);
    constructor(readonly title: string, readonly pages: int = 3) {
    }

    describe(): string {
        return this.hidden;
    }
}
''')

        then: "a private field has no accessors, and is no member to Java"
        visitor.visited == ["app.Book", "<init>", "<init>", "title", "pages", "describe"]
    }

    void "a visitor that fails as it finishes fails the build"() {
        given:
        visitors = [new FailingVisitor(when)]

        when:
        List<String> errors = buildErrors("app", "export class Origin {\n}\n")

        then:
        errors.any { it.contains(message) }

        where:
        when                 || message
        "failCompilation"    || "compilation refused of app.Origin"
        "throwCompilation"   || "compilation thrown of app.Origin"
        "throwRound"         || "round thrown of app.Origin"
    }

    void "an exception of a round that names an element is reported with the source line of the element"() {
        given:
        visitors = [new FailingVisitor("processingRound")]

        when:
        List<String> errors = buildErrors("app", "\n\nexport class Origin {\n}\n")

        then:
        errors.any { it.contains("app/source.ts:3") && it.contains("round refused") }
    }

    static class RecordingVisitor implements TypeElementVisitor<Object, Object> {

        private final String classType
        private final String elementType
        TypeElementQuery elementQuery = TypeElementQuery.DEFAULT
        List<String> visited = []

        RecordingVisitor(String classType, String elementType) {
            this.classType = classType
            this.elementType = elementType
        }

        @Override
        String getClassType() {
            return classType
        }

        @Override
        String getElementType() {
            return elementType
        }

        @Override
        TypeElementQuery query() {
            return elementQuery
        }

        @Override
        void start(VisitorContext visitorContext) {
            visited.clear()
        }

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            visited << element.name
        }

        @Override
        void visitConstructor(ConstructorElement element, VisitorContext context) {
            visited << element.name
        }

        @Override
        void visitMethod(MethodElement element, VisitorContext context) {
            visited << element.name
        }

        @Override
        void visitField(FieldElement element, VisitorContext context) {
            visited << element.name
        }

        @Override
        void visitEnumConstant(EnumConstantElement element, VisitorContext context) {
            visited << element.name
        }
    }

    static class FailingVisitor implements TypeElementVisitor<Object, Object> {

        private final String when
        private Element visited

        FailingVisitor(String when) {
            this.when = when
        }

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            visited = element
        }

        @Override
        void finishRound(VisitorContext context) {
            if (visited != null && when == "throwRound") {
                throw new IllegalStateException("round thrown of " + visited.name)
            }
            if (visited != null && when == "processingRound") {
                throw new ProcessingException(visited, "round refused")
            }
        }

        @Override
        void finishCompilation(VisitorContext context) {
            if (visited != null && when == "failCompilation") {
                context.fail("compilation refused of " + visited.name, null)
            }
            if (visited != null && when == "throwCompilation") {
                throw new IllegalStateException("compilation thrown of " + visited.name)
            }
        }
    }
}
