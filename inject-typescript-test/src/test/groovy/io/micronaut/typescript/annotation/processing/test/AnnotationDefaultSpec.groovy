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

import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Defaults
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.ParamAnn
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Topic

/**
 * The defaults of the members of annotations that are written as decorators, of annotations of Java and of those
 * TypeScript declares.
 */
class AnnotationDefaultSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String FIXTURES = 'java:io.micronaut.typescript.annotation.processing.test.fixture.annotations'

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    void "the defaults of the members of a Java annotation"() {
        given:
        AnnotationMetadata metadata = buildBeanDefinition("app", "Test", """
import { Defaults, Fruit } from "$FIXTURES";
import { Bean } from "java:io.micronaut.context.annotation";

@Defaults({ intArray3: 1, stringArray4: "X", boolArray4: false, fruitArray4: Fruit.APPLE })
@Bean
export class Test {
}
""").annotationMetadata
        Map<CharSequence, Object> defaults = metadata.getDefaultValues(Defaults.name)
        AnnotationValue<?> value = metadata.getAnnotation(Defaults.name)

        expect:
        defaults["num"] == 10
        defaults["bool"] == false
        defaults["intArray1"] == new int[0]
        defaults["intArray2"] == [1, 2, 3] as int[]
        defaults["intArray3"] == null
        defaults["stringArray1"] == new String[0]
        defaults["stringArray2"] == [""] as String[]
        defaults["stringArray3"] == ["A"] as String[]
        defaults["stringArray4"] == null
        defaults["boolArray1"] == new boolean[0]
        defaults["boolArray2"] == [true] as boolean[]
        defaults["boolArray3"] == [false] as boolean[]
        defaults["boolArray4"] == null
        defaults["fruitArray1"] == new String[0]
        defaults["fruitArray2"] == ["PLUM"] as String[]
        defaults["fruitArray3"] == ["APPLE", "PEAR"] as String[]
        defaults["fruitArray4"] == null
        defaults["classesArray1"] == new AnnotationClassValue[0]
        defaults["classesArray2"] == [new AnnotationClassValue(String)] as AnnotationClassValue[]
        defaults["ann"] == named("foo")
        defaults["annotationsArray1"] == new AnnotationValue[0]
        defaults["annotationsArray2"] == [named("foo"), named("bar")] as AnnotationValue[]

        and:
        value.getRequiredValue("num", Integer) == 10
        !value.getRequiredValue("bool", Boolean)
        value.getRequiredValue("intArray1", int[]) == new int[0]
        value.getRequiredValue("intArray2", int[]) == [1, 2, 3] as int[]
        value.getRequiredValue("intArray3", int[]) == [1] as int[]
        value.getRequiredValue("stringArray1", String[]) == new String[0]
        value.getRequiredValue("stringArray2", String[]) == [""] as String[]
        value.getRequiredValue("stringArray3", String[]) == ["A"] as String[]
        value.getRequiredValue("fruitArray1", String[]) == new String[0]
        value.getRequiredValue("fruitArray2", String[]) == ["PLUM"] as String[]
        value.getRequiredValue("fruitArray3", String[]) == ["APPLE", "PEAR"] as String[]
    }

    void "the defaults of an annotation of TypeScript: #kind"() {
        given:
        def definition = buildBeanDefinition("app", "Test", """
import { Fruit, Nested } from "$FIXTURES";
import { Bean, Requires } from "java:io.micronaut.context.annotation";
import { AnnotationMetadata } from "java:io.micronaut.core.annotation";
import { Locale } from "java:java.util";
import { annotation } from "micronaut";
import type { int, JavaClassLiteral, long } from "micronaut";

const NAME = "constant";
const COUNT = 7;
class Constants {
    static readonly NAME = "of a class";
}
enum Colour {
    Red = "red",
    Green = "green"
}

class OwnMembers {
    text?: string = "own";
    count?: long = 1;
}
export const Own = annotation(OwnMembers);

class DefaultsMembers {
    $member;
}
const Defaults = annotation(DefaultsMembers);

@Bean
@Defaults
export class Test {
}
""")
        AnnotationValue<?> value = definition.getAnnotation("app.Defaults")

        expect:
        value.defaultValues[name] == expected

        where:
        kind                           | name    | member                                                   | expected
        "a constant"                   | "text"  | "text?: string = NAME"                                   | "constant"
        "a constant of a class"        | "text"  | "text?: string = Constants.NAME"                         | "of a class"
        "a constant of a Java type"    | "text"  | "text?: string = AnnotationMetadata.VALUE_MEMBER"        | "value"
        "a constant that is a number"  | "count" | "count?: int = COUNT"                                    | 7
        "a constant for a long"        | "count" | "count?: long = COUNT"                                   | 7L
        "a number for a long"          | "count" | "count?: long = 42"                                      | 42L
        "a whole number for a double"  | "ratio" | "ratio?: number = 2"                                     | 2d
        "a negative number"            | "count" | "count?: int = -1"                                       | -1
        "a number without a type"      | "ratio" | "ratio? = 0.5"                                           | 0.5d
        "a flag"                       | "flag"  | "flag?: boolean = false"                                 | false
        "an empty array"               | "names" | "names?: string[] = []"                                  | [] as String[]
        "an array of constants"        | "names" | "names?: string[] = [NAME, Constants.NAME]"              | ["constant", "of a class"] as String[]
        "an array of Java constants"   | "names" | "names?: string[] = [AnnotationMetadata.VALUE_MEMBER]"   | ["value"] as String[]
        "an array of numbers"          | "ids"   | "ids?: int[] = [1, 2]"                                   | [1, 2] as int[]
        "an array of longs"            | "ids"   | "ids?: long[] = [1, COUNT]"                              | [1L, 7L] as long[]
        "an enum of Java"              | "fruit" | "fruit?: Fruit = Fruit.PEAR"                             | "PEAR"
        "an enum of TypeScript"        | "shade" | "shade?: Colour = Colour.Green"                          | "GREEN"
        "a class of Java"              | "type"  | "type?: JavaClassLiteral = Locale"                       | new AnnotationClassValue("java.util.Locale")
        "a class of TypeScript"        | "type"  | "type?: JavaClassLiteral = Constants"                    | new AnnotationClassValue("app.Constants")
        "an array of enums of Java"    | "fruit" | "fruit?: Fruit[] = [Fruit.PEAR, Fruit.PLUM]"             | ["PEAR", "PLUM"] as String[]
        "an array of enums"            | "shade" | "shade?: Colour[] = [Colour.Green]"                      | ["GREEN"] as String[]
        "an array of classes"          | "type"  | "type?: JavaClassLiteral[] = [Locale, Constants]"        | ["java.util.Locale", "app.Constants"].collect { new AnnotationClassValue(it) } as AnnotationClassValue[]
        "an annotation"                | "inner" | "inner?: typeof Own = Own({ text: '\"q\"', count: 2 })" | own(2)
        "an annotation without members"| "inner" | "inner?: typeof Own = Own"                               | AnnotationValue.builder("app.Own").build()
        "an array of annotations"      | "inner" | "inner?: (typeof Own)[] = [Own({ text: '\"q\"', count: 2 }), Own]" | [own(2), AnnotationValue.builder("app.Own").build()] as AnnotationValue[]
    }

    void "a default an optional member leaves out is empty, and is written for an annotation of a constructor parameter"() {
        given:
        def definition = buildBeanDefinition("app", "Test", """
import { ParamAnn, Topic } from "$FIXTURES";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

@Singleton
export class Foo {
}

@Bindable
class OwnAnnMembers {
    value?: string = "default";
}
const OwnAnn = annotation(OwnAnnMembers);
const Counted = annotation<{ name: string; count?: int }>();

@Singleton
@Topic("test")
@Counted({ name: "one" })
export class Test {
    constructor(@ParamAnn foos: Foo[], @OwnAnn foo: Foo) {
    }
}
""")

        expect:
        definition.getAnnotationValuesByType(Topic)[0].getRequiredValue("qos", Integer) == 1
        definition.getAnnotation("app.Counted").getRequiredValue("count", Integer) == 0

        and:
        definition.constructor.arguments[0].annotationMetadata.getAnnotationType(ParamAnn.name).isPresent()
        definition.constructor.arguments[1].annotationMetadata.getAnnotationType("app.OwnAnn").isPresent()
        definition.constructor.arguments[1].annotationMetadata.getDefaultValue("app.OwnAnn", "value", String).get() == "default"
    }

    void "an empty default of a member that takes annotations is no array of their type: #what"() {
        given: "annotations of the shape of those that document the responses of an operation"
        java(*["Content", "Header", "Link", "Extension"].collect { """
package apiresponses;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
public @interface Fake$it {
    String name() default "";
}
""" }, '''
package apiresponses;

import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
@Repeatable(FakeApiResponses.class)
public @interface FakeApiResponse {
    String responseCode() default "";
    String description() default "";
    FakeContent[] content() default {};
    FakeHeader[] headers() default {};
    FakeLink[] links() default {};
    FakeExtension[] extensions() default {};
}
''', '''
package apiresponses;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
public @interface FakeApiResponses {
    FakeApiResponse[] value() default {};
    FakeExtension[] extensions() default {};
}
''')
        def definition = buildBeanDefinition("app", "HelloController", """
import { FakeApiResponse, FakeApiResponses } from "java:apiresponses";
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class HelloController {
    @Executable
    $decorators
    hello(): string {
        return "hello";
    }
}
""")
        AnnotationMetadata metadata = definition.getRequiredMethod("hello").annotationMetadata
        Map<CharSequence, Object> responseDefaults = metadata.getDefaultValues("apiresponses.FakeApiResponse")
        Map<CharSequence, Object> containerDefaults = metadata.getDefaultValues("apiresponses.FakeApiResponses")
        def type = { String name -> definition.getClass().classLoader.loadClass("apiresponses.Fake" + name) }

        expect: "a definition that named the type would not load where the type is on the class path of the build alone"
        metadata.getAnnotationValuesByName("apiresponses.FakeApiResponse")*.stringValue("responseCode")*.get() == codes
        responseDefaults["content"] != null && responseDefaults["content"].getClass().componentType != type("Content")
        responseDefaults["headers"] != null && responseDefaults["headers"].getClass().componentType != type("Header")
        responseDefaults["links"] != null && responseDefaults["links"].getClass().componentType != type("Link")
        responseDefaults["extensions"] != null && responseDefaults["extensions"].getClass().componentType != type("Extension")

        and: "those of the container, where the method has one"
        codes.size() == 1 || containerDefaults["extensions"] != null
        codes.size() == 1 || containerDefaults["extensions"].getClass().componentType != type("Extension")

        where:
        what                        | codes          | decorators
        "the container written out" | ["200", "202"] | '@FakeApiResponses([FakeApiResponse({ responseCode: "200", description: "Says hello" }), FakeApiResponse({ responseCode: "202", description: "Accepted" })])'
        "the decorator twice"       | ["200", "202"] | '@FakeApiResponse({ responseCode: "200", description: "Says hello" })\n    @FakeApiResponse({ responseCode: "202", description: "Accepted" })'
        "the decorator once"        | ["200"]        | '@FakeApiResponse({ responseCode: "200", description: "Says hello" })'
    }

    void "the annotations a visitor nests in an annotation it adds are completed: #declared"() {
        given:
        AnnotationValue<?> added = null
        if (declared == "in Java") {
            java('''
package complete;

import io.micronaut.context.annotation.NonBinding;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Cylinders {
    int value();
    @NonBinding
    String description() default "";
    String unit() default "count";
}
''', '''
package complete;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Engine {
    Cylinders cylinders();
    Cylinders[] spares() default {};
    String name() default "v8";
}
''')
        }
        visitors << new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (element.name != "complete.Test") {
                    return
                }
                def eight = AnnotationValue.builder("complete.Cylinders").member("value", 8).build()
                def two = AnnotationValue.builder("complete.Cylinders").member("value", 2).member("unit", "pairs").build()
                element.annotate(AnnotationValue.builder("complete.Engine").member("cylinders", eight).member("spares", eight, two).build())
                added = element.getAnnotation("complete.Engine")
            }
        }
        def definition = buildBeanDefinition("complete", "Test", source)

        expect: "the nested annotation carries the defaults and non-binding members of its type, and its own values"
        added.defaultValues["name"] == "v8"
        def nested = added.getAnnotation("cylinders").get()
        nested.intValue().asInt == 8
        nested.stringValues(AnnotationUtil.NON_BINDING_ATTRIBUTE) as Set == ["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        nested.defaultValues == [unit: "count"]

        and: "so do the annotations nested in an array"
        def spares = added.getAnnotations("spares")
        spares*.intValue()*.asInt == [8, 2]
        spares*.stringValue("unit")*.orElse(null) == [null, "pairs"]
        spares.every { it.defaultValues == [unit: "count"] }
        spares.every { it.stringValues(AnnotationUtil.NON_BINDING_ATTRIBUTE).contains("description") }

        and: "the written metadata records the non-binding members"
        def written = definition.annotationMetadata.getAnnotation("complete.Engine")
        written.getAnnotation("cylinders").get().stringValues(AnnotationUtil.NON_BINDING_ATTRIBUTE) as Set == ["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        written.getAnnotations("spares").every { it.stringValues(AnnotationUtil.NON_BINDING_ATTRIBUTE).contains("description") }

        where:
        declared << ["in Java", "in TypeScript"]
        source << ['''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
}
''', '''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

class CylindersMembers {
    declare value: int;
    @NonBinding description?: string = "";
    unit?: string = "count";
}
export const Cylinders = annotation(CylindersMembers);

class EngineMembers {
    declare cylinders: typeof Cylinders;
    declare spares: (typeof Cylinders)[];
    name?: string = "v8";
}
export const Engine = annotation(EngineMembers);

@Singleton
export class Test {
}
''']
    }

    void "every default is reported through the visitor context, and what the element and the definition have: #declared"() {
        given:
        Map<CharSequence, Object> fromContext = null
        Map<CharSequence, Object> fromAnnotation = null
        if (declared == "in Java") {
            java('''
package defaults;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Nested {
    String name() default "nested";
}
''', '''
package defaults;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Defaults {
    enum Colour { RED, GREEN }

    String stringValue() default "foo";
    String emptyStringValue() default "";
    int intValue() default 42;
    Colour enumValue() default Colour.GREEN;
    Class<?> classValue() default String.class;
    String[] stringArray() default {"a", "b"};
    String[] emptyArray() default {};
    Nested nested() default @Nested(name = "n");
}
''')
        }
        visitors << new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (element.simpleName == "Test") {
                    fromContext = context.getAnnotationDefaultValues("defaults.Defaults")
                    fromAnnotation = element.getAnnotation("defaults.Defaults")?.defaultValues
                }
            }
        }
        AnnotationValue<?> compiled = buildBeanDefinition("defaults", "Test", source).getAnnotation("defaults.Defaults")

        expect: "every declared default, including the empty string and the empty array"
        describe(fromContext) == "[classValue:AnnotationClassValue(java.lang.String), " +
            "emptyArray:String[], " +
            "emptyStringValue:String(), " +
            "enumValue:String(GREEN), " +
            "intValue:Integer(42), " +
            "nested:AnnotationValue(defaults.Nested, [name:n]), " +
            "stringArray:String[String(a), String(b)], " +
            "stringValue:String(foo)]"

        and: "the annotation of the element and the written metadata leave the empty string out"
        [fromAnnotation, compiled.defaultValues].every {
            describe(it) == "[classValue:AnnotationClassValue(java.lang.String), " +
                "emptyArray:String[], " +
                "enumValue:String(GREEN), " +
                "intValue:Integer(42), " +
                "nested:AnnotationValue(defaults.Nested, [name:n]), " +
                "stringArray:String[String(a), String(b)], " +
                "stringValue:String(foo)]"
        }

        and: "a value binding the member to the empty string is the same annotation, both ways"
        value(emptyStringValue: "").matches(compiled)
        compiled.matches(value(emptyStringValue: ""))
        new AnnotationValue("defaults.Defaults", [emptyStringValue: ""] as Map<CharSequence, Object>, compiled.defaultValues).matches(compiled)

        and: "another value of it, or the empty string for a member with another default, is not"
        !value(emptyStringValue: "x").matches(compiled)
        !compiled.matches(value(emptyStringValue: "x"))
        !value(stringValue: "").matches(compiled)
        !compiled.matches(value(stringValue: ""))

        where:
        declared << ["in Java", "by a class of TypeScript"]
        source << ['''
import { Bean } from "java:io.micronaut.context.annotation";
import { Defaults } from "java:defaults";

@Defaults
@Bean
export class Test {
}
''', '''
import { Bean } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";
import type { int, JavaClassLiteral } from "micronaut";

export enum Colour {
    RED = "red",
    GREEN = "green"
}

class NestedMembers {
    name?: string = "nested";
}
export const Nested = annotation(NestedMembers);

class DefaultsMembers {
    stringValue?: string = "foo";
    emptyStringValue?: string = "";
    intValue?: int = 42;
    enumValue?: Colour = Colour.GREEN;
    classValue?: JavaClassLiteral = String;
    stringArray?: string[] = ["a", "b"];
    emptyArray?: string[] = [];
    nested?: typeof Nested = Nested({ name: "n" });
}
export const Defaults = annotation(DefaultsMembers);

@Defaults
@Bean
export class Test {
}
''']
    }

    private static AnnotationValue<?> value(Map<String, Object> members) {
        return new AnnotationValue("defaults.Defaults", members as Map<CharSequence, Object>)
    }

    // The values, in an order and with their types
    private static String describe(Map<CharSequence, Object> values) {
        return values.collectEntries { name, value -> [(name.toString()): render(value)] }.sort { it.key }.toString()
    }

    private static String render(Object value) {
        if (value.class.array) {
            return "${value.class.componentType.simpleName}[" + (value as Object[]).collect { render(it) }.join(", ") + "]"
        }
        if (value instanceof AnnotationClassValue) {
            return "AnnotationClassValue(${value.name})"
        }
        if (value instanceof AnnotationValue) {
            return "AnnotationValue(${value.annotationName}, ${value.values})"
        }
        return "${value.class.simpleName}($value)"
    }

    private static AnnotationValue<?> own(long count) {
        return AnnotationValue.builder("app.Own").member("text", '"q"').member("count", count).build()
    }

    private static AnnotationValue<?> named(String value) {
        return AnnotationValue.builder(Defaults.Named).value(value).build()
    }
}
