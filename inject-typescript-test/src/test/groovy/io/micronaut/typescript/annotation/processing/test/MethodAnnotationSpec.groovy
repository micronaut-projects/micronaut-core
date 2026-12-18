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
import io.micronaut.context.annotation.ConfigurationReader
import io.micronaut.context.annotation.Executable
import io.micronaut.context.annotation.Property
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.ParameterElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import jakarta.inject.Named
import jakarta.validation.constraints.Size

/**
 * What a method and a parameter have of the annotations of the class, of the Java method that is implemented and of
 * their type.
 */
class MethodAnnotationSpec extends AbstractTypeScriptTypeElementSpec {

    private Closure<?> starting = { }

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new TypeElementVisitor<Object, Object>() {
            @Override
            void start(VisitorContext visitorContext) {
                starting.call(visitorContext)
            }
        }]
    }

    void "a method has the annotations of its class, which are not declared"() {
        given:
        AnnotationMetadata method = buildBeanDefinition("app", "Test", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
    @Executable
    someMethod(): void {
    }
}
''').getRequiredMethod("someMethod").annotationMetadata

        expect:
        method.getAnnotationNamesByStereotype(AnnotationUtil.SCOPE).contains(AnnotationUtil.SINGLETON)
        method.declaredAnnotationNames.contains(Executable.name)
        method.annotationNames.contains(Executable.name)
        method.annotationNames.contains(AnnotationUtil.SINGLETON)
        !method.declaredAnnotationNames.contains(AnnotationUtil.SINGLETON)
        !method.getDeclaredAnnotationNamesByStereotype(AnnotationUtil.SCOPE).contains(AnnotationUtil.SINGLETON)
        !method.isDeclaredAnnotationPresent(AnnotationUtil.SINGLETON)
        method.isAnnotationPresent(AnnotationUtil.SINGLETON)
        method.hasAnnotation(AnnotationUtil.SINGLETON)
        method.hasDeclaredAnnotation(Executable)
        !method.hasDeclaredAnnotation(AnnotationUtil.SINGLETON)
        method.findAnnotation(AnnotationUtil.SINGLETON).isPresent()
    }

    void "what a method says overrides what its class says of the same annotation: #kind"() {
        given:
        // before the visitors of Micronaut, one of which works out the prefix of a configuration reader, and replaces what the class says
        AnnotationMetadata method = null
        starting = { VisitorContext context ->
            ClassElement element = context.getClassElement("app.Test").get()
            method = new AnnotationMetadataHierarchy(element.targetAnnotationMetadata, element.findMethod("someMethod").get().methodAnnotationMetadata.targetAnnotationMetadata)
        }
        AnnotationMetadata written = buildBeanDefinition("app", "Test", """
import { Bean, ConfigurationProperties, Executable, Property } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";
import type { int } from "micronaut";

class NestedMembers {
    num?: int = 10;
    value?: string;
}
export const Nested = annotation(NestedMembers);

$onClass
export class Test {
    @Executable
    $onMethod
    someMethod(): void {
    }
}
""").getRequiredMethod("someMethod").annotationMetadata

        expect:
        [method, ((AnnotationMetadataHierarchy) method).merge()].each { AnnotationMetadata metadata ->
            values.each { name, value -> assert metadata.stringValue(annotation, name).get() == value }
        }
        written.stringValue(annotation, values.keySet().first()).get() == values.values().first()
        annotation != "app.Nested" || written.getAnnotation(annotation).get("num", Integer).get() == 10

        where:
        kind                    | annotation          | values
        "one value"             | Property            | [value: "abc"]
        "with defaults"         | "app.Nested"        | [value: "hello"]
        "each member by itself" | ConfigurationReader | [prefix: "qwe", includes: "abc", excludes: "foo"]
        onClass << ['@Bean @Property({ name: "myprop", value: "xyz" })', '@Bean @Nested', '@ConfigurationProperties({ value: "xyz", includes: "abc", excludes: "lol" })']
        onMethod << ['@Property({ name: "myprop", value: "abc" })', '@Nested("hello")', '@ConfigurationProperties({ value: "qwe", excludes: "foo" })']
    }

    void "what a method declares leaves out what the method it implements has"() {
        given:
        java(*contract())
        String source = '''
import { Contract, MyAnn } from "java:beside";

export class Bare implements Contract {
    place(name: string): void {
    }
}

@MyAnn("class")
export class Annotated implements Contract {
    @MyAnn("impl-one")
    @MyAnn("impl-two")
    place(@MyAnn("impl-param") name: string): void {
    }
}
'''

        expect:
        buildClassElement("app", source, "Bare") { ClassElement element ->
            MethodElement method = element.findMethod("place").get()
            ParameterElement parameter = method.parameters[0]
            assert values(method.methodAnnotationMetadata) == ["interface"]
            assert method.methodAnnotationMetadata.hasAnnotation("beside.MyAnns")
            assert values(method.declaredMethodAnnotationMetadata).empty
            assert !method.declaredMethodAnnotationMetadata.hasAnnotation("beside.MyAnns")
            assert method.declaredMethodAnnotationMetadata.isEmpty()
            assert values(parameter.annotationMetadata) == ["interface-param"]
            assert values(parameter.annotationMetadata.declaredMetadata).empty
            true
        }
        buildClassElement("app", source, "Annotated") { ClassElement element ->
            MethodElement method = element.findMethod("place").get()
            ParameterElement parameter = method.parameters[0]
            assert values(method.methodAnnotationMetadata) as Set == ["impl-one", "impl-two", "interface"] as Set
            assert values(method.declaredMethodAnnotationMetadata) == ["impl-one", "impl-two"]
            assert method.declaredMethodAnnotationMetadata.hasAnnotation("beside.MyAnns")
            assert values(parameter.annotationMetadata.declaredMetadata) == ["impl-param"]
            true
        }

        when: "read from an introspection"
        def introspection = buildBeanIntrospection("app", "Data", '''
import { Contract, MyAnn } from "java:beside";
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
@MyAnn("class")
export class Data implements Contract {
    @Executable
    @MyAnn("impl-one")
    @MyAnn("impl-two")
    place(name: string): void {
    }
}
''')
        AnnotationMetadata method = introspection.beanMethods.first().annotationMetadata
        // the first call narrows the class and the method to the method, the second one to its declaration
        AnnotationMetadata declared = method.declaredMetadata.declaredMetadata

        then:
        values(method) as Set == ["impl-one", "impl-two", "interface", "class"] as Set
        values(declared) == ["impl-one", "impl-two"]
        values(declared.declaredMetadata) == ["impl-one", "impl-two"]
    }

    void "a parameter has its annotations and those of the parameter of the Java method it implements"() {
        given:
        java('''
package beside;

import java.lang.annotation.*;

@Inherited
@Retention(RetentionPolicy.RUNTIME)
@jakarta.inject.Named("foo")
public @interface MyAnn {
}
''', '''
package beside;

public interface TestApi {
    void test(@MyAnn String id);
}
''')
        Closure<AnnotationMetadata> parameter = { String type ->
            buildClassElement("app", '''
import { TestApi } from "java:beside";
import { Named, Singleton } from "java:jakarta.inject";
import { PostConstruct } from "java:jakarta.annotation";
import { Executable } from "java:io.micronaut.context.annotation";
import { Size } from "java:jakarta.validation.constraints";
import type { bytes } from "micronaut";

@Singleton
export class Own {
    test(@Named("foo") id: string): void {
    }
}

@Singleton
export class Bytes {
    @Executable
    test(@Size({ max: 1024 }) id: bytes): void {
    }
}

@Singleton
export class Implementing implements TestApi {
    test(id: string): void {
    }
}
''', type) { MutableAnnotationMetadata.of(it.findMethod("test").get().parameters[0].targetAnnotationMetadata) }
        }
        AnnotationMetadata implementing = parameter("Implementing")

        expect:
        parameter("Own").hasDeclaredAnnotation(AnnotationUtil.NAMED)
        parameter("Own").getValue(AnnotationUtil.NAMED).get() == "foo"
        parameter("Bytes").hasDeclaredAnnotation(Size)

        and:
        !implementing.hasDeclaredAnnotation(AnnotationUtil.NAMED)
        implementing.hasStereotype(AnnotationUtil.NAMED)
        implementing.getValue(AnnotationUtil.NAMED).get() == "foo"
        implementing.stringValue(AnnotationUtil.NAMED).get() == "foo"
    }

    void "whether a parameter may be null is inherited where the annotation says so"() {
        given:
        java('''
package beside;

import jakarta.annotation.Nullable;
import java.lang.annotation.*;

@Inherited
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.FIELD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Nullable
public @interface InheritedNullable {
}
''', '''
package beside;

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;

@Controller
public interface ControllerInterface {
    @Get(value = "/inherited", produces = "application/json")
    default String inherited(@Nullable(inherited = true) @Header("header1") String header1) {
        return header1;
    }

    @Get(value = "/inherited2", produces = "application/json")
    default String inherited2(@NonNull(inherited = true) @Header("header1") String header1) {
        return header1;
    }

    @Get(value = "/inherited3", produces = "application/json")
    default String inherited3(@InheritedNullable @Header("header1") String header1) {
        return header1;
    }
}
''')
        BeanDefinition definition = buildBeanDefinition("app", "ControllerImplementation", '''
import { ControllerInterface } from "java:beside";
import { Nullable } from "java:io.micronaut.core.annotation";
import { Controller, Get, Header } from "java:io.micronaut.http.annotation";

@Controller
export class ControllerImplementation implements ControllerInterface.Required {
    @Get("/defined")
    defined(@Nullable @Header("header1") header1: string): string {
        return header1;
    }

    inherited(header1: string): string {
        return header1;
    }

    inherited2(header1: string): string {
        return header1;
    }

    inherited3(header1: string): string {
        return header1;
    }
}
''')
        def argument = { String name -> definition.findMethod(name, String).get().arguments.first() }

        expect:
        argument("defined").isNullable()
        argument("inherited").isNullable()
        argument("inherited2").isNonNull()
        argument("inherited3").isNullable()
    }

    void "what a method returns may be null where its type says so"() {
        given:
        AnnotationMetadata metadata = buildClassElement("app", '''
export class Test {
    testMethod(): string | null {
        return null;
    }
}
''', "Test") { MutableAnnotationMetadata.of(it.findMethod("testMethod").get().methodAnnotationMetadata.targetAnnotationMetadata) }

        expect:
        metadata.declaredAnnotationNames == [AnnotationUtil.NULLABLE] as Set
        metadata.declaredStereotypeAnnotationNames.empty
        metadata.annotationNames.size() == 1
    }

    private static List<String> values(AnnotationMetadata metadata) {
        return metadata.getAnnotationValuesByName("beside.MyAnn")*.stringValue()*.get()
    }

    private static String[] contract() {
        return ['''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.PARAMETER})
@Repeatable(MyAnns.class)
@Inherited
public @interface MyAnn {
    String value();
}
''', '''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.PARAMETER})
@Inherited
public @interface MyAnns {
    MyAnn[] value();
}
''', '''
package beside;

public interface Contract {
    @MyAnn("interface")
    void place(@MyAnn("interface-param") String name);
}
''']
    }
}
