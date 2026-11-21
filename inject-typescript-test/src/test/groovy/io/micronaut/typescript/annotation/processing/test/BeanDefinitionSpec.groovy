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
import io.micronaut.core.annotation.AnnotationValueProvider
import io.micronaut.core.annotation.Order
import io.micronaut.core.type.GenericPlaceholder
import io.micronaut.core.type.TypeInformation
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.typescript.compiler.TypeScriptCompilationException
import jakarta.inject.Named
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import spock.lang.PendingFeature
import spock.lang.Unroll

import java.util.function.Function

/**
 * The TypeScript counterpart of the Python and Java {@code BeanDefinitionSpec}: the same expectations of a bean
 * definition, for the same beans written in TypeScript.
 */
class BeanDefinitionSpec extends AbstractTypeScriptTypeElementSpec {

    @Unroll
    void "test getTypeString for format #format"() {
        given:
        def definition = buildBeanDefinition("app", "TypeStringService", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class TypeStringService {
}
''')

        expect:
        definition.asArgument().getTypeString(format) == result

        where:
        format                                    | result
        TypeInformation.TypeFormat.SIMPLE         | "TypeStringService"
        TypeInformation.TypeFormat.QUALIFIED      | "app.TypeStringService"
        TypeInformation.TypeFormat.SHORTENED      | "a.TypeStringService"
        TypeInformation.TypeFormat.ANSI_SIMPLE    | "\u001B[0;36mTypeStringService\u001B[0m"
        TypeInformation.TypeFormat.ANSI_QUALIFIED | "\u001B[0;36mapp.TypeStringService\u001B[0m"
        TypeInformation.TypeFormat.ANSI_SHORTENED | "\u001B[0;36ma.TypeStringService\u001B[0m"
    }

    void "test declared generic placeholders from definition"() {
        when:
        def definition = buildBeanDefinition("app", "GenericService", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class GenericService<K, V> {
}
''')

        then:
        definition.getGenericBeanType().getTypeString(true) == "GenericService<Object, Object>"
    }

    void "test declared generic placeholders from reference"() {
        when:
        def reference = buildBeanDefinitionReference("app", "GenericService", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class GenericService<K, V> {
}
''')

        then:
        reference.getGenericBeanType().getTypeString(true) == "GenericService<Object, Object>"
    }

    void "test declared generic placeholders from reference with inheritance"() {
        when:
        def reference = buildBeanDefinitionReference("app", "DefaultKafkaConsumerConfiguration", '''
import { Singleton } from "java:jakarta.inject";
import { Requires } from "java:io.micronaut.context.annotation";

export class KafkaDefaultConfiguration {
}

export class AbstractKafkaConfiguration<K, V> {
}

export class AbstractKafkaConsumerConfiguration<K, V> extends AbstractKafkaConfiguration<K, V> {
}

@Singleton
@Requires({ beans: [KafkaDefaultConfiguration] })
export class DefaultKafkaConsumerConfiguration<K, V> extends AbstractKafkaConsumerConfiguration<K, V> {
}
''')

        then:
        reference.getGenericBeanType().getTypeString(true) == "DefaultKafkaConsumerConfiguration<Object, Object>"
    }

    void "test limit the exposed bean types"() {
        when:
        def definition = buildBeanDefinition("app", "RunnableService", '''
import { Singleton } from "java:jakarta.inject";
import { Bean } from "java:io.micronaut.context.annotation";
import { Runnable } from "java:java.lang";

@Singleton
@Bean({ typed: [Runnable] })
export class RunnableService implements Runnable {
    run(): void {
    }
}
''')

        then:
        definition.exposedTypes == [Runnable] as Set
    }

    void "test limit the exposed bean types from reference"() {
        when:
        def reference = buildBeanDefinitionReference("app", "RunnableService", '''
import { Singleton } from "java:jakarta.inject";
import { Bean } from "java:io.micronaut.context.annotation";
import { Runnable } from "java:java.lang";

@Singleton
@Bean({ typed: [Runnable] })
export class RunnableService implements Runnable {
    run(): void {
    }
}
''')

        then:
        reference.exposedTypes == [Runnable] as Set
    }

    void "test fail compilation on invalid exposed bean type"() {
        when:
        buildBeanDefinition("app", "NotRunnableService", '''
import { Singleton } from "java:jakarta.inject";
import { Bean } from "java:io.micronaut.context.annotation";
import { Runnable } from "java:java.lang";

@Singleton
@Bean({ typed: [Runnable] })
export class NotRunnableService {
}
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Bean defines an exposed type [java.lang.Runnable] that is not implemented by the bean type")
    }

    void "test fail compilation on a type error in the source"() {
        when:
        buildBeanDefinition("app", "Broken", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Broken {
    count: number = "three";
}
''')

        then:
        def e = thrown(TypeScriptCompilationException)
        e.message.contains("src/app/source.ts(6,5): TS2322: Type 'string' is not assignable to type 'number'.")
    }

    void "test a constant of a Java type is its value in a decorator"() {
        given:
        def definition = buildBeanDefinition("app", "Greetings", '''
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Order } from "java:io.micronaut.core.annotation";
import { Ordered } from "java:io.micronaut.core.order";

@Controller("/greetings")
@Order(Ordered.HIGHEST_PRECEDENCE)
export class Greetings {
    @Get({ produces: MediaType.TEXT_PLAIN, consumes: [MediaType.TEXT_PLAIN, MediaType.APPLICATION_JSON] })
    index(): string {
        return "Hello";
    }
}
''')
        def method = definition.executableMethods.find { it.methodName == "index" }

        expect: "a string where the member is one, in an array too, and a number"
        method.stringValues("io.micronaut.http.annotation.Get", "produces") == ["text/plain"] as String[]
        method.stringValues("io.micronaut.http.annotation.Get", "consumes") == ["text/plain", "application/json"] as String[]
        definition.intValue(Order).getAsInt() == Integer.MIN_VALUE
    }

    void "test a constant of a TypeScript class is its value in a decorator"() {
        given:
        def definition = buildBeanDefinition("app", "Greetings", '''
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Order } from "java:io.micronaut.core.annotation";
import { Named } from "java:jakarta.inject";

export class Paths {
    static readonly GREETINGS = "/greetings";
    static readonly FIRST = -5;
}

@Controller(Paths.GREETINGS)
@Order(Paths.FIRST)
@Named(Greetings.NAME)
export class Greetings {
    static readonly NAME = "main";

    @Get({ uris: [Paths.GREETINGS, "/hello"] })
    index(): string {
        return "Hello";
    }
}
''')
        def method = definition.executableMethods.find { it.methodName == "index" }

        expect: "of another class and of the class itself, a string and a number, in an array too"
        definition.stringValue("io.micronaut.http.annotation.Controller").get() == "/greetings"
        definition.intValue(Order).getAsInt() == -5
        definition.stringValue("jakarta.inject.Named").get() == "main"
        method.stringValues("io.micronaut.http.annotation.Get", "uris") == ["/greetings", "/hello"] as String[]
    }

    void "test what a promise may give is nullable where it may be null"() {
        given:
        def definition = buildBeanDefinition("app", "Gate", '''
import { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";

@Controller("/gate")
export class Gate {
    @Get("/maybe")
    async maybe(request: HttpRequest<unknown>): Promise<HttpResponse<string> | null> {
        return null;
    }

    @Get("/always")
    async always(request: HttpRequest<unknown>): Promise<HttpResponse<string>> {
        return HttpResponse.ok("open");
    }
}
''')
        def given = { String name -> definition.executableMethods.find { it.methodName == name }.returnType.asArgument().firstTypeVariable.get() }

        expect: "the type inside the promise says so to Java, as Java writes it on a type argument"
        given("maybe").type.name == "io.micronaut.http.HttpResponse"
        given("maybe").isNullable()
        !given("always").isNullable()
    }

    void "test what a promise may give is nullable where it is a class or an enum of TypeScript (BL110)"() {
        given:
        def definition = buildBeanDefinition("app", "Shelf", '''
import { Controller, Get } from "java:io.micronaut.http.annotation";

export class Book {
    title = "";
}

export enum Shade {
    LIGHT = "LIGHT",
    DARK = "DARK"
}

@Controller("/shelf")
export class Shelf {
    @Get("/maybe")
    async maybe(): Promise<Book | null> {
        return null;
    }

    @Get("/always")
    async always(): Promise<Book> {
        return new Book();
    }

    @Get("/shade")
    async shade(): Promise<Shade | null> {
        return null;
    }
}
''')
        def given = { String name -> definition.executableMethods.find { it.methodName == name }.returnType.asArgument().firstTypeVariable.get() }

        expect: "the class stays the class, and its use is nullable where the promise may give null"
        given("maybe").type.name == "app.Book"
        given("maybe").isNullable()
        !given("always").isNullable()
        given("always").type.name == "app.Book"
        given("shade").type.name == "app.Shade"
        given("shade").isNullable()
    }

    void "test a field of a Java type that is no string is refused where a decorator takes a string"() {
        when:
        buildBeanDefinition("app", "Greetings", '''
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";

@Controller("/greetings")
export class Greetings {
    @Get({ produces: MediaType.TEXT_PLAIN_TYPE })
    index(): string {
        return "Hello";
    }
}
''')

        then: "by the TypeScript compiler, from the type the declarations give the field"
        def e = thrown(RuntimeException)
        e.message.contains("src/app/source.ts(7,")
        e.message.contains("TS2769")
    }

    void "test order annotation"() {
        given:
        def definition = buildBeanDefinition("app", "OrderedService", '''
import { Singleton } from "java:jakarta.inject";
import { Order } from "java:io.micronaut.core.annotation";

@Singleton
@Order(10)
export class OrderedService {
}
''')

        expect:
        definition.intValue(Order).getAsInt() == 10
    }

    @Unroll
    void "test priority annotation maps to order preserving #priority"() {
        given:
        def definition = buildBeanDefinition("app", "PriorityService", """
import { Priority } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
@Priority(${priority})
export class PriorityService {
}
""")

        expect:
        definition.intValue(Order).getAsInt() == priority

        where:
        priority << [10, -3]
    }

    void "test qualifier for named only"() {
        given:
        def definition = buildBeanDefinition("app", "NamedService", '''
import { Named } from "java:jakarta.inject";

@Named("foo")
export class NamedService {
}
''')

        expect:
        definition.getDeclaredQualifier() == Qualifiers.byName("foo")
    }

    void "test named qualifier from constant"() {
        given:
        def definition = buildBeanDefinition("app", "NamedConstantService", '''
import { Named, Singleton } from "java:jakarta.inject";

const NAME = "testing123";

@Named(NAME)
@Singleton
export class NamedConstantService {
}
''')

        expect:
        definition.stringValue(AnnotationUtil.NAMED).get() == "testing123"
        definition.getDeclaredQualifier() == Qualifiers.byName("testing123")
    }

    void "test synthesize named annotation from bean definition"() {
        given:
        def definition = buildBeanDefinition("app", "NamedService", '''
import { Named, Singleton } from "java:jakarta.inject";

@Named("test")
@Singleton
export class NamedService {
}
''')

        when:
        def annotation = definition.synthesize(Named, AnnotationUtil.NAMED)

        then:
        annotation.toString() == "@jakarta.inject.Named(value=test)"
        annotation.value() == "test"
        definition.synthesizeDeclared(Named, AnnotationUtil.NAMED).value() == "test"
        annotation instanceof AnnotationValueProvider
        annotation.annotationValue()
    }

    void "test implicit named qualifier on type"() {
        given:
        def definition = buildBeanDefinition("app", "FooBar", '''
import { Named } from "java:jakarta.inject";

@Named
export class FooBar {
}
''')

        expect:
        definition.stringValue(AnnotationUtil.NAMED).get() == "fooBar"
    }

    void "test implicit named qualifier on type via stereotype"() {
        given:
        def definition = buildBeanDefinition("app", "FooBar", '''
import { Named, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

const Meta = annotation(Qualifier, Named);

@Meta
@Singleton
export class FooBar {
}
''')

        expect:
        definition.stringValue(AnnotationUtil.NAMED).get() == "fooBar"
    }

    void "test no qualifier for scoped bean"() {
        given:
        def definition = buildBeanDefinition("app", "ScopedService", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class ScopedService {
}
''')

        expect:
        definition.getDeclaredQualifier() == null
    }

    void "test bean definition computed state"() {
        given:
        def definition = buildBeanDefinition("app", "PrimaryService", '''
import { Singleton } from "java:jakarta.inject";
import { Primary } from "java:io.micronaut.context.annotation";

@Singleton
@Primary
export class PrimaryService {
}
''')

        expect:
        definition != null
        definition.isSingleton()
        !definition.isIterable()
        definition.isPrimary()
        definition.getScopeName().get() == AnnotationUtil.SINGLETON
    }

    void "test qualifier annotation"() {
        given:
        def definition = buildBeanDefinition("app", "QualifiedService", '''
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";

const MyQualifier = annotation(Qualifier);

@MyQualifier
export class QualifiedService {
}
''')

        expect:
        definition.getDeclaredQualifier() == Qualifiers.byAnnotation(definition.getAnnotationMetadata(), "app.MyQualifier")
        definition.getAnnotationNameByStereotype(AnnotationUtil.QUALIFIER).get() == "app.MyQualifier"
    }

    void "test qualifier annotation with members declared by a type argument"() {
        given:
        def definition = buildBeanDefinition("app", "QualifiedService", '''
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

const Cylinders = annotation<{ value: int; description?: string }>(Qualifier);

@Cylinders({ value: 8 })
export class QualifiedService {
}
''')

        expect:
        definition.annotationMetadata.getAnnotationNameByStereotype(AnnotationUtil.QUALIFIER).get() == "app.Cylinders"
        definition.intValue("app.Cylinders", "value").asInt == 8
        !definition.stringValue("app.Cylinders", "description").isPresent()
    }

    void "test an annotation declared in TypeScript checks how it is applied"() {
        when: "a required member is left out"
        buildBeanDefinition("app", "QualifiedService", '''
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

const Cylinders = annotation<{ value: int; description?: string }>(Qualifier);

@Cylinders
export class QualifiedService {
}
''')

        then:
        TypeScriptCompilationException e = thrown()
        e.message.contains("source.ts(8,2): TS1238")

        when: "a member has the wrong type"
        buildBeanDefinition("app", "QualifiedService", '''
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

const Cylinders = annotation<{ value: int; description?: string }>(Qualifier);

@Cylinders({ value: "eight" })
export class QualifiedService {
}
''')

        then:
        e = thrown()
        e.message.contains("TS2322")

        when: "the call is given anything but annotations"
        buildBeanDefinition("app", "QualifiedService", '''
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";

const Cylinders = annotation<{ description?: string }>(Qualifier, { description: { default: "none" } });

@Cylinders
export class QualifiedService {
}
''')

        then:
        e = thrown()
        e.message.contains("source.ts(5,")
        e.message.contains("TS2353")
    }

    void "test implicit named qualifier on type via stereotype declared by a class"() {
        given:
        def definition = buildBeanDefinition("app", "FooBar", '''
import { Named, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

@Qualifier
@Named
export class MetaMembers {
}
const Meta = annotation(MetaMembers);

@Meta
@Singleton
export class FooBar {
}
''')

        expect:
        definition.stringValue(AnnotationUtil.NAMED).get() == "fooBar"
    }

    void "test qualifier annotation declared by a class"() {
        given:
        def reference = buildBeanDefinitionReference("app", "QualifiedService", '''
import { Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

@Qualifier
@Singleton
export class MyQualifierMembers {
}
const MyQualifier = annotation(MyQualifierMembers);

@MyQualifier()
export class QualifiedService {
}
''')
        def definition = reference.load()

        expect:
        definition.getDeclaredQualifier() == Qualifiers.byAnnotation(definition.getAnnotationMetadata(), "app.MyQualifier")
        definition.getAnnotationNameByStereotype(AnnotationUtil.QUALIFIER).get() == "app.MyQualifier"

        and: "the scope came from the annotation, and the class that declares it is no bean"
        definition.isSingleton()
        !reference.class.classLoader.getResource('app/$MyQualifierMembers$Definition.class')
        !reference.class.classLoader.getResource('app/MyQualifierMembers.class')
    }

    void "test non binding qualifier member metadata"() {
        given:
        String typeScript = '''
import { Qualifier } from "java:jakarta.inject";
import { NonBinding } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";
import type { int } from "micronaut";

@Qualifier
export class CylindersMembers {
    declare value: int;
    @NonBinding description?: string;
    turbo?: boolean = true;
    fuels?: string[] = ["petrol", "e85"];
}
const Cylinders = annotation(CylindersMembers);

@Cylinders({ value: 8, description: "test" })
export class QualifiedService {
}
'''
        def definition = buildBeanDefinition("app", "QualifiedService", typeScript)

        expect:
        definition
            .getAnnotationMetadata()
            .getAnnotation(AnnotationUtil.QUALIFIER)
            .stringValues(AnnotationUtil.NON_BINDING_ATTRIBUTE) as Set == ["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        definition
            .annotationMetadata
            .getAnnotationNameByStereotype(AnnotationUtil.QUALIFIER).get() == "app.Cylinders"
        definition.intValue("app.Cylinders", "value").asInt == 8
        definition.stringValue("app.Cylinders", "description").get() == "test"

        and: "the initializers are the defaults of the members"
        definition.annotationMetadata.getDefaultValue("app.Cylinders", "turbo", Boolean).get()
        definition.annotationMetadata.getDefaultValue("app.Cylinders", "fuels", String[]).get() == ["petrol", "e85"] as String[]
        // an empty default is not recorded, as for an annotation written in Java
        !definition.annotationMetadata.getDefaultValue("app.Cylinders", "description", String).isPresent()

        and: "the annotation is written as a Java annotation type"
        String cylinders = buildStubSources("app", typeScript)["app.Cylinders"]
        cylinders.contains("@Retention(RetentionPolicy.RUNTIME)\n@Qualifier\npublic @interface Cylinders {")
        cylinders.contains("int value();")
        cylinders.contains("@NonBinding\n  String description() default \"\";")
        cylinders.contains("boolean turbo() default true;")
        cylinders.contains("String[] fuels() default {\"petrol\", \"e85\"};")
    }

    void "test an annotation declared by a class checks how it is applied"() {
        when: "a required member is left out"
        buildBeanDefinition("app", "QualifiedService", '''
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

@Qualifier
export class CylindersMembers {
    declare value: int;
    description?: string;
}
const Cylinders = annotation(CylindersMembers);

@Cylinders({ description: "none" })
export class QualifiedService {
}
''')

        then:
        TypeScriptCompilationException e = thrown()
        e.message.contains("source.ts(13,")
        // the argument is neither the members nor the value alone
        e.message.contains("CylindersMembers")

        when: "a member has the wrong type"
        buildBeanDefinition("app", "QualifiedService", '''
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

@Qualifier
export class CylindersMembers {
    declare value: int;
}
const Cylinders = annotation(CylindersMembers);

@Cylinders({ value: "eight" })
export class QualifiedService {
}
''')

        then:
        e = thrown()
        e.message.contains("TS2322")
    }

    void "test a bean definition is built from the elements of the TypeScript source"() {
        given:
        String typeScript = '''
import { Named, Singleton } from "java:jakarta.inject";

@Singleton
export class Engine {
}

@Singleton
export class Car {
    constructor(@Named("v8") private readonly engine: Engine, private readonly plate: string | null) {
    }

    start(): string {
        return "started";
    }
}
'''
        def element = buildClassElement("app", typeScript, "Car") { ClassElement car ->
            def constructor = car.primaryConstructor.get()
            [
                elementType     : car.getClass().simpleName,
                nativeType      : car.nativeType.getClass().simpleName,
                singleton       : car.hasAnnotation(AnnotationUtil.SINGLETON),
                parameters      : constructor.parameters*.name,
                parameterTypes  : constructor.parameters*.type*.name,
                engineElement   : constructor.parameters[0].type.getClass().simpleName,
                named           : constructor.parameters[0].stringValue(AnnotationUtil.NAMED).orElse(null),
                nullable        : constructor.parameters*.isNullable(),
                methods         : car.getEnclosedElements(ElementQuery.ALL_METHODS)*.name,
            ]
        }
        def definition = buildBeanDefinition("app", "Car", typeScript)

        expect: "the element is a TypeScript one, read from the model of the source"
        element.elementType == "TypeScriptClassElement"
        element.nativeType == "Type"
        element.singleton
        element.parameters == ["engine", "plate"]
        element.parameterTypes == ["app.Engine", "java.lang.String"]
        element.engineElement == "TypeScriptClassElement"
        element.named == "v8"
        element.methods == ["start"]

        and: "a type that includes null is nullable, which Java says with an annotation"
        element.nullable == [false, true]

        and: "the definition says the same"
        definition.constructor.arguments*.name == ["engine", "plate"]
        definition.constructor.arguments[0].annotationMetadata.stringValue(AnnotationUtil.NAMED).get() == "v8"
        definition.constructor.arguments[1].isDeclaredNullable()
    }

    void "test the Java type of a TypeScript class carries no annotation"() {
        given:
        String typeScript = '''
import { Named, Singleton } from "java:jakarta.inject";
import { Get } from "java:io.micronaut.http.annotation";
import type { JavaList } from "micronaut";

interface Titled<T> {
    title(): T;
}

@Singleton
@Named("books")
export class BookService<T extends Titled<string>> implements Titled<string> {
    constructor(@Named("title") private readonly name: string) {
    }

    title(): string {
        return this.name;
    }

    @Get("/books")
    list(filter: string | null, limit: number): JavaList<T> {
        throw new Error();
    }

    static create<S extends Titled<string>>(first: S): BookService<S> {
        throw new Error();
    }
}
'''
        Map<String, String> sources = buildStubSources("app", typeScript)
        String service = sources["app.BookService"]

        expect: "the decorators are in the model, and nothing of them in the Java source"
        compiler().compile(["app/source.ts": typeScript]).modules()[0].types()
            .find { it.name() == "BookService" }.annotations()*.name() == ["jakarta.inject.Singleton", "jakarta.inject.Named"]
        !(service =~ /Singleton|Named|Get/)

        and: "the Java type has the shape of the TypeScript one"
        sources.keySet() == ["app.Titled", "app.BookService", "app.BookServiceTargetTypeMapping"] as Set
        sources["app.Titled"].contains("public interface Titled<T>")
        sources["app.Titled"].contains("T title();")
        service.contains("public class BookService<T extends Titled<String>> implements Titled<String>")
        service.contains("protected BookService(JsConstruction internal)")
        service.contains("public BookService(String name)")
        service.contains("public String title()")
        service.contains("public List<T> list(String filter, double limit)")
        service.contains("public static <S extends Titled<String>> BookService<S> create(S first)")
        service.contains("new io.micronaut.context.typescript.JsBean(\"/app/source.js\", \"BookService\", new Object[]{name})")
        service.contains("this.micronautJsBean.call(\"title\", java.lang.String.class, new Object[]{})")
        service.contains("JsRuntime.statics(\"/app/source.js\", \"BookService\").call(\"create\", ")
    }

    @Unroll
    void "test #annotation abstract class is registered as an abstract bean definition"() {
        // Python's counterpart is a Protocol, which becomes a Java interface and has no definition. A decorator
        // cannot sit on a TypeScript interface, so the nearest form is an abstract class, which is what Java has too
        given:
        def definition = buildBeanDefinition("app", "MyProtocol", """
${importStatement}

@${annotation}
export abstract class MyProtocol {
}
""")

        expect:
        definition.isAbstract()

        where:
        importStatement                                                   | annotation
        'import { Singleton } from "java:jakarta.inject";'                | "Singleton"
        'import { Controller } from "java:io.micronaut.http.annotation";' | "Controller"
    }

    void "test deep type parameters are created in definition"() {
        given:
        def definition = buildBeanDefinition("app", "DeepGenericService", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class DeepGenericService {
    constructor(private readonly deepList: string[][][]) {
    }
}
''')

        expect:
        definition != null
        def constructor = definition.getConstructor()

        def param = constructor.getArguments()[0]
        param.getTypeParameters().length == 1
        def param1 = param.getTypeParameters()[0]
        param1.getTypeParameters().length == 1
        def param2 = param1.getTypeParameters()[0]
        param2.getTypeParameters().length == 1
        def param3 = param2.getTypeParameters()[0]
        param3.getType() == String.class
    }

    void "test type arguments for java function interface"() {
        given:
        def definition = buildBeanDefinition("app", "MyFunction", '''
import { Function } from "java:java.util.function";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class MyFunction implements Function.Required<string, string> {
    apply(value: string): string {
        return value;
    }
}
''')

        expect:
        definition != null
        definition.getTypeArguments(Function).size() == 2
        definition.getTypeArguments(Function)[0].name == "T"
        definition.getTypeArguments(Function)[1].name == "R"
        definition.getTypeArguments(Function)[0].type == String
        definition.getTypeArguments(Function)[1].type == String
    }

    void "test recursive generic type arguments from definition"() {
        given:
        def definition = buildBeanDefinition("app", "RecursiveService", '''
import { Singleton } from "java:jakarta.inject";

export class RecursiveGeneric<T extends RecursiveGeneric<T>> {
}

@Singleton
export class RecursiveService extends RecursiveGeneric<RecursiveService> {
}
''')

        expect:
        definition != null
        definition.getTypeArguments("app.RecursiveGeneric").size() == 1
        definition.getTypeArguments("app.RecursiveGeneric")[0].type.name == "app.RecursiveService"
    }

    void "test generic bean type from factory method"() {
        given:
        def context = buildContext('''\
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

export class X<T> {
}

export class Y extends X<Y> {
}

@Factory
export class TestFactory {
    @Bean
    @Singleton
    method(): X<Y> {
        return new Y();
    }
}
''')

        when:
        def xType = context.classLoader.loadClass("app.X")
        def definitions = context.getBeanDefinitions(xType)

        then:
        definitions.size() == 1
        definitions.iterator().next().getGenericBeanType().getTypeString(true) == "X<Y>"

        cleanup:
        context.close()
    }

    void "test resolved generic type arguments are not type variables"() {
        given:
        def definition = buildBeanDefinition("app", "TestSerde", '''
import { Singleton } from "java:jakarta.inject";

interface Serializer<T> {
}

interface Deserializer<T> {
}

interface Serde<T> extends Serializer<T>, Deserializer<T> {
}

@Singleton
export class TestSerde implements Serde<object> {
}
''')

        when:
        def serdeTypeParam = definition.getTypeArguments("app.Serde")[0]
        def serializerTypeParam = definition.getTypeArguments("app.Serializer")[0]
        def deserializerTypeParam = definition.getTypeArguments("app.Deserializer")[0]

        then:
        !serdeTypeParam.isTypeVariable()
        !(serdeTypeParam instanceof GenericPlaceholder)
        !serializerTypeParam.isTypeVariable()
        !(serializerTypeParam instanceof GenericPlaceholder)
        !deserializerTypeParam.isTypeVariable()
        !(deserializerTypeParam instanceof GenericPlaceholder)
    }

    @PendingFeature(reason = "TypeScript has no annotations on type arguments, so the constraints have nowhere to be written")
    void "test annotation metadata present on deep type parameters of definition"() {
        expect:
        false
    }

    void "test constructor injection of an interface and a named parameter"() {
        given:
        def definition = buildBeanDefinition("app", "BookService", '''
import { Named, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

interface Book {
    title: string;
}

interface BookRepository {
    findById(id: int): Promise<Book | null>;
}

@Singleton
export class BookService {
    constructor(private readonly books: BookRepository, @Named("audit") private readonly audit: string[]) {
    }

    find(id: int): Promise<Book | null> {
        return this.books.findById(id);
    }
}
''')

        expect: "the interface TypeScript erases is the type Micronaut injects by"
        def arguments = definition.getConstructor().getArguments()
        arguments[0].name == "books"
        arguments[0].type.name == "app.BookRepository"
        arguments[0].type.isInterface()
        arguments[1].name == "audit"
        arguments[1].type == List
        arguments[1].getTypeParameters()[0].type == String
        arguments[1].annotationMetadata.stringValue(AnnotationUtil.NAMED).get() == "audit"

        and: "a method keeps its Java signature"
        def find = definition.beanType.getMethod("find", int)
        find.genericReturnType.typeName == "java.util.concurrent.CompletionStage<app.Book>"
    }
}
