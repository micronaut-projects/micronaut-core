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

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Executable
import io.micronaut.context.annotation.Prototype
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Marker
import spock.lang.PendingFeature

/**
 * A visitor annotates the elements of a class: the class itself, a field, a method, a parameter, what a method returns,
 * a property, and the type of one of those.
 */
class AnnotateElementSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String ONE = Marker.name

    // what a type the members name is, without annotations of its own
    private static final String PART = '''
export class Part {
    private name = "";

    getName(): string {
        return this.name;
    }

    setName(name: string): void {
        this.name = name;
    }
}
'''

    private static final String IMPORTS = '''
import { Bean, Executable, Property } from "java:io.micronaut.context.annotation";
import { ReflectiveAccess } from "java:io.micronaut.core.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inject } from "java:jakarta.inject";
''' + PART

    private Closure<?> visiting
    private int visited

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (element.name == "app.Annotated") {
                    visited++
                    visiting.call(element, context)
                }
            }
        }]
    }

    void "a visitor annotates a class, and the bean definition has it: #seen"() {
        given:
        visiting = { ClassElement element, VisitorContext context ->
            element.annotate(Marker)
            element.annotate(Prototype)
            // an element of the class that is asked for again has it too
            ClassElement again = context.getClassElement(element.name).get()
            assert again.hasAnnotation(Marker)
            assert again.hasAnnotation(Prototype)
        }
        BeanDefinition definition = buildBeanDefinition("app", "Annotated", IMPORTS + "export class Annotated {\n" + member + "\n}")

        expect:
        visited == 1
        definition.hasAnnotation(Marker)
        definition.hasDeclaredAnnotation(Prototype)
        definition.scopeName.get() == Prototype.name

        where:
        seen               | member
        "a method"         | '@Executable myMethod(): string { return ""; }'
        "a private method" | '@Executable @ReflectiveAccess private myMethod(): string { return ""; }'
        "a private field"  | '@Property({ name: "xyz" }) private myField!: string;'
        "nothing"          | ''
    }

    void "a visitor annotates an injected field, and the injection point has it"() {
        given:
        visiting = { ClassElement element, VisitorContext context ->
            def myField1 = element.findField("myField1").get()
            assert names(myField1) == [AnnotationUtil.INJECT]

            myField1.annotate(Marker)

            assert names(myField1) == [AnnotationUtil.INJECT, ONE]
            assertNoTypeAnnotations(myField1.type)
            assertNoTypeAnnotations(myField1.genericType)
            assert names(context.getClassElement("app.Annotated").get().findField("myField1").get()) == [AnnotationUtil.INJECT, ONE]

            // the field of the same type does not have it
            def myField2 = element.findField("myField2").get()
            assert names(myField2) == [AnnotationUtil.INJECT]
            assertNoTypeAnnotations(myField2.type)
            assertNoTypeAnnotations(myField2.genericType)
            assert names(context.getClassElement("app.Annotated").get().findField("myField2").get()) == [AnnotationUtil.INJECT]
            assert context.getClassElement("app.Part").get().annotationMetadata.isEmpty()
        }
        BeanDefinition definition = buildBeanDefinition("app", "Annotated", IMPORTS + '''
@Bean
export class Annotated {
    @Inject myField1!: Part;
    @Inject myField2!: Part;
}
''')

        expect:
        visited == 1
        definition.injectedFields*.name == ["myField1", "myField2"]
        definition.injectedFields[0].asArgument().annotationMetadata.hasAnnotation(Marker)
        !definition.injectedFields[1].asArgument().annotationMetadata.hasAnnotation(Marker)
    }

    void "a visitor annotates the type of an injected field: #kind"() {
        given:
        visiting = { ClassElement element, VisitorContext context ->
            assertTypeUse(context, { ClassElement type -> type.findField("myField1").get().with { [it.type, it.genericType] } },
                { ClassElement type -> type.findField("myField2").get().with { [it.type, it.genericType] } })
        }
        BeanDefinition definition = buildBeanDefinition("app", "Annotated", IMPORTS + source)

        expect:
        visited == 1
        definition.injectedFields*.name == ["myField1", "myField2"]
        definition.injectedFields[0].asArgument().annotationMetadata.hasAnnotation(Marker)
        !definition.injectedFields[1].asArgument().annotationMetadata.hasAnnotation(Marker)

        where:
        kind << ["a class", "a type variable", "a type variable of the class that is extended", "a type argument of the class that is extended"]
        source << ['''
@Bean
export class Annotated {
    @Inject myField1!: Part;
    @Inject myField2!: Part;
}
''', '''
@Bean
export class Annotated<T extends Part> {
    @Inject myField1!: T;
    @Inject myField2!: T;
}
''', '''
export abstract class Base<S> {
    @Inject myField1!: S;
    @Inject myField2!: S;
}

@Bean
export class Annotated<K extends Part> extends Base<K> {
}
''', '''
export abstract class Base<S> {
    @Inject myField1!: S;
    @Inject myField2!: S;
}

@Bean
export class Annotated extends Base<Part> {
}
''']
    }

    void "a visitor annotates a method, and what it returns has it as well"() {
        given:
        visiting = { ClassElement element, VisitorContext context ->
            MethodElement myMethod1 = element.findMethod("myMethod1").get()
            assert names(myMethod1) == [Executable.name, Bean.name]

            myMethod1.annotate(Marker)

            assert names(myMethod1) == [Executable.name, Bean.name, ONE]
            assertNoTypeAnnotations(myMethod1.returnType)
            assert names(context.getClassElement("app.Annotated").get().findMethod("myMethod1").get()) == [Executable.name, Bean.name, ONE]

            MethodElement myMethod2 = element.findMethod("myMethod2").get()
            assert names(myMethod2) == [Executable.name, Bean.name]
            assertNoTypeAnnotations(myMethod2.returnType)
            assert names(context.getClassElement("app.Annotated").get().findMethod("myMethod2").get()) == [Executable.name, Bean.name]
            assert context.getClassElement("app.Part").get().annotationMetadata.isEmpty()
        }
        BeanDefinition definition = buildBeanDefinition("app", "Annotated", IMPORTS + '''
@Bean
export class Annotated {
    @Executable
    myMethod1(): Part {
        return new Part();
    }

    @Executable
    myMethod2(): Part {
        return new Part();
    }
}
''')

        expect:
        visited == 1
        definition.getRequiredMethod("myMethod1").hasAnnotation(Marker)
        definition.getRequiredMethod("myMethod1").returnType.annotationMetadata.hasAnnotation(Marker)
        definition.getRequiredMethod("myMethod1").returnType.asArgument().annotationMetadata.hasAnnotation(Marker)

        and:
        !definition.getRequiredMethod("myMethod2").hasAnnotation(Marker)
        !definition.getRequiredMethod("myMethod2").returnType.annotationMetadata.hasAnnotation(Marker)
        !definition.getRequiredMethod("myMethod2").returnType.asArgument().annotationMetadata.hasAnnotation(Marker)
    }

    void "a visitor annotates a parameter of a method"() {
        given:
        visiting = { ClassElement element, VisitorContext context ->
            def parameter = element.findMethod("receive").get().parameters[0]
            parameter.annotate("foo.bar.ParameterAnn") { it.member("foo", "bar") }
            assert parameter.stringValue("foo.bar.ParameterAnn", "foo").get() == "bar"
            assert context.getClassElement("app.Annotated").get().findMethod("receive").get().parameters[0]
                .stringValue("foo.bar.ParameterAnn", "foo").get() == "bar"
            assert context.getClassElement("app.Part").get().annotationMetadata.isEmpty()
        }
        BeanDefinition definition = buildBeanDefinition("app", "Annotated", IMPORTS + '''
@Bean
export class Annotated {
    @Executable
    receive(param: Part): Part {
        return param;
    }
}
''')
        def method = definition.findPossibleMethods("receive").findAny().get()

        expect:
        visited == 1
        method.arguments[0].annotationMetadata.stringValue("foo.bar.ParameterAnn", "foo").get() == "bar"
        !method.hasAnnotation("foo.bar.ParameterAnn")
        !method.returnType.annotationMetadata.hasAnnotation("foo.bar.ParameterAnn")
    }

    void "a visitor annotates the type of a parameter: #kind"() {
        given:
        visiting = { ClassElement element, VisitorContext context ->
            assertTypeUse(context, { ClassElement type -> type.findMethod("myMethod1").get().parameters[0].with { [it.type, it.genericType] } },
                { ClassElement type -> type.findMethod("myMethod2").get().parameters[0].with { [it.type, it.genericType] } })
            assert element.findMethod("myMethod1").get().returnType.annotationMetadata.isEmpty()
            assert element.findMethod("myMethod1").get().genericReturnType.annotationMetadata.isEmpty()
        }
        BeanDefinition definition = buildBeanDefinition("app", "Annotated", IMPORTS + source)
        def method1 = definition.findPossibleMethods("myMethod1").findAny().get()
        def method2 = definition.findPossibleMethods("myMethod2").findAny().get()

        expect:
        visited == 1
        method1.arguments[0].simpleName == "Part"
        method1.returnType.simpleName == "Part"
        method1.arguments[0].annotationMetadata.hasAnnotation(Marker)
        !method1.returnType.annotationMetadata.hasAnnotation(Marker)
        !method1.returnType.asArgument().annotationMetadata.hasAnnotation(Marker)
        !method1.hasAnnotation(Marker)

        and:
        !method2.arguments[0].annotationMetadata.hasAnnotation(Marker)
        !method2.returnType.annotationMetadata.hasAnnotation(Marker)
        !method2.returnType.asArgument().annotationMetadata.hasAnnotation(Marker)
        !method2.hasAnnotation(Marker)

        where:
        kind << ["a class", "a type variable", "a type variable of the method", "a type variable of the class that is extended",
                 "a type argument of the class that is extended"]
        source << generics { String name, String variables, String type -> "@Executable $name$variables(param: $type): $type { return param; }" }
    }

    @PendingFeature(reason = "A type of Java that a member names is the element of the Java class, so the annotation is put on the class and every use of it has it")
    void "a visitor annotates the type of a parameter: a class of Java"() {
        given:
        visiting = { ClassElement element, VisitorContext context ->
            element.findMethod("myMethod1").get().parameters[0].type.annotate(Marker)
            assert !context.getClassElement("java.util.Locale").get().hasAnnotation(Marker)
        }
        BeanDefinition definition = buildBeanDefinition("app", "Annotated", IMPORTS + '''
import type { Locale } from "java:java.util";

@Bean
export class Annotated {
    @Executable
    myMethod1(param: Locale): void {
    }

    @Executable
    myMethod2(param: Locale): void {
    }
}
''')

        expect:
        visited == 1
        definition.findPossibleMethods("myMethod1").findAny().get().arguments[0].annotationMetadata.hasAnnotation(Marker)
        !definition.findPossibleMethods("myMethod2").findAny().get().arguments[0].annotationMetadata.hasAnnotation(Marker)
    }

    void "a visitor annotates the type a method returns: #kind"() {
        given:
        visiting = { ClassElement element, VisitorContext context ->
            assertTypeUse(context, { ClassElement type -> type.findMethod("myMethod1").get().with { [it.returnType, it.genericReturnType] } },
                { ClassElement type -> type.findMethod("myMethod2").get().with { [it.returnType, it.genericReturnType] } })
        }
        BeanDefinition definition = buildBeanDefinition("app", "Annotated", IMPORTS + source)
        def method1 = definition.getRequiredMethod("myMethod1")
        def method2 = definition.getRequiredMethod("myMethod2")

        expect:
        visited == 1
        method1.returnType.simpleName == "Part"
        method1.returnType.annotationMetadata.hasAnnotation(Marker)
        method1.returnType.asArgument().annotationMetadata.hasAnnotation(Marker)
        !method1.hasAnnotation(Marker)

        and:
        !method2.returnType.annotationMetadata.hasAnnotation(Marker)
        !method2.returnType.asArgument().annotationMetadata.hasAnnotation(Marker)
        !method2.hasAnnotation(Marker)

        where:
        kind << ["a class", "a type variable", "a type variable of the method", "a type variable of the class that is extended",
                 "a type argument of the class that is extended"]
        source << generics { String name, String variables, String type -> "@Executable $name$variables(): $type { throw new Error(); }" }
    }

    void "a visitor annotates a property of a data class: #kind"() {
        given:
        visiting = { ClassElement element, VisitorContext context ->
            def properties = element.beanProperties
            assert properties*.name == ["firstName", "lastName"]
            assert names(properties[0]) == []
            assertNoTypeAnnotations(properties[0].type)
            assertNoTypeAnnotations(properties[0].genericType)

            properties[0].annotate(Marker)

            [properties[0], context.getClassElement("app.Annotated").get().beanProperties[0]].each {
                assert names(it) == [ONE]
                assertNoTypeAnnotations(it.type)
                assertNoTypeAnnotations(it.genericType)
                // the property is its field
                it.field.ifPresent { field -> assert names(field) == [ONE] }
            }
            [properties[1], context.getClassElement("app.Annotated").get().beanProperties[1]].each {
                assert names(it) == []
                assertNoTypeAnnotations(it.type)
                assertNoTypeAnnotations(it.genericType)
                it.field.ifPresent { field -> assert names(field) == [] }
            }
        }
        def introspection = buildBeanIntrospection("app", "Annotated", IMPORTS + source)
        def property1 = introspection.getRequiredProperty("firstName", String)
        def property2 = introspection.getRequiredProperty("lastName", String)

        expect:
        visited == 1
        property1.hasAnnotation(Marker)
        property1.asArgument().annotationMetadata.hasAnnotation(Marker)
        !property2.hasAnnotation(Marker)
        !property2.asArgument().annotationMetadata.hasAnnotation(Marker)

        where:
        kind << ["fields", "parameters of the constructor", "readonly fields"]
        source << ['''
@Introspected
export class Annotated {
    firstName = "";
    lastName = "";
}
''', '''
@Introspected
export class Annotated {
    constructor(readonly firstName: string, readonly lastName: string) {
    }
}
''', '''
@Introspected
export class Annotated {
    readonly firstName: string = "";
    readonly lastName: string = "";
}
''']
    }

    // The shapes of the members the visitors look at: two methods that name Part, or a type variable bound by it
    private static List<String> generics(Closure<String> method) {
        def methods = { String variables, String type -> method("myMethod1", variables, type) + "\n" + method("myMethod2", variables, type) }
        return [
            "@Bean\nexport class Annotated {\n" + methods("", "Part") + "\n}",
            "@Bean\nexport class Annotated<T extends Part> {\n" + methods("", "T") + "\n}",
            "@Bean\nexport class Annotated<T extends Part> {\n" + methods("<K extends T>", "K") + "\n}",
            "export abstract class Base<S> {\n" + methods("", "S") + "\n}\n@Bean\nexport class Annotated<K extends Part> extends Base<K> {\n}",
            "export abstract class Base<S> {\n" + methods("", "S") + "\n}\n@Bean\nexport class Annotated extends Base<Part> {\n}"
        ]*.toString()
    }

    // Without what the build says of a property that has a default, for a visitor that describes the application:
    // that is the subject of ApiDescriptionSpec
    private static List<String> names(element) {
        return element.annotationMetadata.annotationNames.toList() - ["io.swagger.v3.oas.annotations.media.Schema"]
    }

    private static void assertNoTypeAnnotations(ClassElement type) {
        assert names(type) == []
        assert type.typeAnnotationMetadata.annotationNames.empty
        assert type.type.annotationMetadata.isEmpty()
    }

    // Annotates the first of the two types a member has, as it is declared and with its type variables resolved, and
    // checks that the annotation is one of that use of the type only
    private static void assertTypeUse(VisitorContext context, Closure<List<ClassElement>> first, Closure<List<ClassElement>> second) {
        ClassElement element = context.getClassElement("app.Annotated").get()
        def (ClassElement type, ClassElement genericType) = first(element)
        if (type instanceof GenericPlaceholderElement && element.superType.isPresent()) {
            // a member the class inherits: the generic type is what the class binds the variable to, where Java has the
            // variable, which says what it resolves to
            assert genericType instanceof GenericPlaceholderElement ? genericType.variableName == "K" : genericType.name == "app.Part"
        } else if (type instanceof GenericPlaceholderElement) {
            assert genericType instanceof GenericPlaceholderElement
            assert type.genericNativeType == genericType.genericNativeType
            assert type.variableName == genericType.variableName
        }
        assert names(type) == []
        assert names(genericType) == []

        type.annotate(Marker)

        (first(element) + [type, genericType] + first(context.getClassElement("app.Annotated").get())).each {
            assert names(it) == [ONE]
            assert it.typeAnnotationMetadata.annotationNames.toList() == [ONE]
            // the class itself does not have it
            assert it.type.annotationMetadata.isEmpty()
            assert it.type.typeAnnotationMetadata.isEmpty()
        }
        (second(element) + second(context.getClassElement("app.Annotated").get())).each {
            assert it.annotationMetadata.isEmpty()
            assert it.typeAnnotationMetadata.isEmpty()
        }
        ClassElement part = context.getClassElement("app.Part").get()
        assert part.annotationMetadata.isEmpty()
        assert part.typeAnnotationMetadata.isEmpty()
        assert part.methods*.name as Set == ["getName", "setName"] as Set
    }
}
