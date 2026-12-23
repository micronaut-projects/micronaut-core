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
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.http.annotation.Get
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

/**
 * The members of annotations by their kinds: arrays without an element, the primitive types of Java, constants as
 * defaults, and members with a constraint.
 */
class AnnotationMemberKindSpec extends AbstractTypeScriptTypeElementSpec {

    // the component type of each array member, which is the one an element of it has
    private static final Map<String, Class<?>> COMPONENT_TYPES = [
        types  : AnnotationClassValue,
        reqs   : AnnotationValue,
        inners : AnnotationValue,
        units  : String,
        strings: String
    ]

    private Closure<?> visitor = { ClassElement element, VisitorContext context -> }

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                visitor.call(element, context)
            }
        }]
    }

    void "an array member of a method that is given no element"() {
        given:
        def method = buildBeanDefinition("app", "Tasks", '''
import { Bean } from "java:io.micronaut.context.annotation";
import { Get } from "java:io.micronaut.http.annotation";

@Bean
export class Tasks {
    @Get({ value: "/tasks", produces: ["application/json"], consumes: [] })
    find(param: string): string | null {
        return null;
    }
}
''').executableMethods[0]

        expect:
        method.stringValues(Get, "consumes") == new String[0]
        method.getAnnotation(Get).values.get("consumes") == new String[0]
        method.stringValues(Get, "produces") == ["application/json"] as String[]
    }

    void "an array member of a Java annotation holds the type an element has, with an element or without"() {
        given:
        java('''
package beside;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Qualifier;
import java.lang.annotation.*;
import java.util.concurrent.TimeUnit;

@Qualifier
@Retention(RetentionPolicy.RUNTIME)
public @interface ArrayMembers {
    String name() default "";
    Class<?>[] types() default {};
    Requires[] reqs() default {};
    Inner[] inners() default {};
    TimeUnit[] units() default {};
    int[] ints() default {};
    String[] strings() default {};
}
''', '''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Inner {
    String value() default "";
}
''')
        String source = '''
import { ArrayMembers, Inner } from "java:beside";
import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { TimeUnit } from "java:java.util.concurrent";

@Singleton
@ArrayMembers({ name: "empty", types: [], reqs: [], inners: [], units: [], ints: [], strings: [] })
export class Empty {
}

@Singleton
@ArrayMembers({ name: "full", types: [Empty], reqs: [Requires({ classes: [] })], inners: [Inner("a")], units: [TimeUnit.SECONDS], ints: [1], strings: ["a"] })
export class Full {
}

@Singleton
@Requires({ classes: [] })
export class JavaEmpty {
}
'''
        Map<CharSequence, Object> compiled = null
        Map<CharSequence, Object> defaults = null
        visitor = { ClassElement element, VisitorContext visiting ->
            if (element.simpleName == "Empty" && element.hasAnnotation("beside.ArrayMembers")) {
                compiled = element.getAnnotation("beside.ArrayMembers").values
                defaults = element.getAnnotation("beside.ArrayMembers").defaultValues
            }
        }
        def context = buildContext(source)
        def empty = getBeanDefinition(context, "app.Empty").getAnnotation("beside.ArrayMembers").values
        def full = getBeanDefinition(context, "app.Full").getAnnotation("beside.ArrayMembers").values

        expect: "as the definitions hold them, and as the builder made them"
        componentTypes(empty) == COMPONENT_TYPES
        componentTypes(full) == COMPONENT_TYPES
        componentTypes(compiled) == COMPONENT_TYPES
        componentTypes(defaults) == COMPONENT_TYPES
        COMPONENT_TYPES.keySet().every { empty[it].length == 0 && compiled[it].length == 0 && defaults[it].length == 0 && full[it].length == 1 }

        and: "an array of a primitive type"
        empty.ints.length == 0
        full.ints as List == [1]

        and: "a member of an annotation of the class path, on a class and nested"
        getBeanDefinition(context, "app.JavaEmpty").getAnnotation(Requires).values.classes.getClass() == AnnotationClassValue[]
        full.reqs[0].values.classes.getClass() == AnnotationClassValue[]

        cleanup:
        context?.close()
    }

    void "an array member of an annotation the sources declare holds the type an element has"() {
        given:
        String source = '''
import { BeanContext } from "java:io.micronaut.context";
import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int, JavaClassOf } from "micronaut";

export enum Mode {
    Solid = "solid",
    Dotted = "dotted"
}

export const Inner = annotation<{ value: string }>();

class ArrayMembersMembers {
    declare name: string;
    types?: JavaClassOf[] = [];
    reqs?: (typeof Requires)[] = [];
    inners?: (typeof Inner)[] = [];
    modes?: Mode[] = [];
    ints?: int[] = [];
    strings?: string[] = [];
}
export const ArrayMembers = annotation(ArrayMembersMembers);
export const Sole = annotation<{ sole: typeof Inner; type: JavaClassOf }>();

@Singleton
@ArrayMembers({ name: "empty", types: [], reqs: [], inners: [], modes: [], ints: [], strings: [] })
export class Empty {
}

@Singleton
@ArrayMembers({ name: "full", types: [Empty], reqs: [Requires({ classes: [] })], inners: [Inner("a")], modes: [Mode.Solid], ints: [1], strings: ["a"] })
@Sole({ sole: Inner("b"), type: BeanContext })
export class Full {
}
'''
        def types = [types: AnnotationClassValue, reqs: AnnotationValue, inners: AnnotationValue, modes: String, strings: String]
        def context = buildContext(source)
        def empty = getBeanDefinition(context, "app.Empty").getAnnotation("app.ArrayMembers").values
        def full = getBeanDefinition(context, "app.Full").getAnnotation("app.ArrayMembers").values
        def sole = getBeanDefinition(context, "app.Full").getAnnotation("app.Sole").values

        expect:
        componentTypes(empty).findAll { it.key in types.keySet() } == types
        componentTypes(full).findAll { it.key in types.keySet() } == types
        types.keySet().every { empty[it].length == 0 && full[it].length == 1 }
        full.modes[0] == "SOLID"
        full.inners[0].stringValue().get() == "a"
        sole.sole.stringValue().get() == "b"
        sole.type.name == "io.micronaut.context.BeanContext"
        full.types[0].name == "app.Empty"
        empty.ints.length == 0
        full.ints as List == [1]

        cleanup:
        context?.close()
    }

    void "a member of an enum or of a union of the sources is the constant of Java"() {
        given:
        def definition = buildBeanDefinition("app", "Painted", '''
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export enum Mode {
    Solid = "solid",
    ExtraLarge = "extra-large"
}

export type Speed = "fast" | "very-slow";

class PaintMembers {
    mode?: Mode = Mode.ExtraLarge;
    other?: Mode = Mode.Solid;
    speed?: Speed = "very-slow";
    speeds?: Speed[] = [];
}
export const Paint = annotation(PaintMembers);

@Singleton
@Paint({ mode: Mode.Solid, speed: "fast", speeds: ["very-slow"] })
export class Painted {
}

@Singleton
@Paint
export class Plain {
}
''')
        def mode = definition.beanType.classLoader.loadClass("app.Mode")
        def speed = definition.beanType.classLoader.loadClass("app.Speed")
        def annotation = definition.synthesize(definition.beanType.classLoader.loadClass("app.Paint"))

        expect:
        definition.stringValue("app.Paint", "mode").get() == "SOLID"
        definition.enumValue("app.Paint", "mode", mode).get().name() == "SOLID"
        definition.enumValue("app.Paint", "speed", speed).get().name() == "FAST"
        definition.stringValues("app.Paint", "speeds") == ["VERY_SLOW"] as String[]

        and: "a default is too"
        annotation.mode().name() == "SOLID"
        annotation.other().name() == "SOLID"
        annotation.annotationType().getMethod("mode").defaultValue.name() == "EXTRA_LARGE"
        annotation.annotationType().getMethod("speed").defaultValue.name() == "VERY_SLOW"
    }

    void "the default of an array member has constants of an enum"() {
        expect:
        buildErrors("app", '''
import { TimeUnit } from "java:java.util.concurrent";
import { annotation } from "micronaut";

class PaintMembers {
    units?: TimeUnit[] = [TimeUnit.SECONDS];
}
export const Paint = annotation(PaintMembers);
''') == []
    }

    private static Map<String, Class<?>> componentTypes(Map<CharSequence, Object> values) {
        return values.findAll { it.value.getClass().array }.collectEntries { member, value -> [(member.toString()): value.getClass().componentType] }
            .findAll { COMPONENT_TYPES.containsKey(it.key) || it.key == "modes" }
    }

    void "a number, and a string of one character, are what the primitive member of a Java annotation takes"() {
        given:
        java('''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Numbers {
    byte b();
    short s() default 0;
    char c() default 'a';
    long l() default 0;
    float f() default 0f;
    double d() default 0.0;
}
''', '''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface ByteFirst {
    byte value();
    String name();
}
''', '''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface NumberArrays {
    byte[] bytes() default {};
    short[] shorts() default {};
    char[] chars() default {};
    long[] longs() default {};
}
''')
        Map<String, Object> read = null
        visitor = { ClassElement element, VisitorContext visiting ->
            if (element.hasAnnotation("beside.ByteFirst")) {
                read = numbers(element) + arrays(element)
            }
        }
        def expected = [b: (byte) 1, s: (short) 2, c: 'x' as char, l: 4L, f: 5.5f, d: 6.5d]
        def context = buildContext('''
import { ByteFirst, NumberArrays, Numbers } from "java:beside";
import { Singleton } from "java:jakarta.inject";

@Singleton
@Numbers({ b: 1, s: 2, c: "x", l: 4, f: 5.5, d: 6.5 })
@ByteFirst({ value: -7, name: "seven" })
@NumberArrays({ bytes: [1, 2], shorts: [3], chars: ["y"], longs: [9007199254740991] })
export class Named {
}

@Singleton
@Numbers({ b: 127 })
export class Defaults {
}
''')
        def named = getBeanDefinition(context, "app.Named")
        def defaults = getBeanDefinition(context, "app.Defaults")
        def expectedArrays = [first: (byte) -7, name: "seven", bytes: [(byte) 1, (byte) 2], shorts: [(short) 3], chars: ['y' as char], longs: [9007199254740991L]]

        expect: "as a visitor reads them"
        read == expected + expectedArrays

        and: "as the definitions hold them"
        numbers(named) == expected
        arrays(named) == expectedArrays
        numbers(defaults) == [b: (byte) 127, s: (short) 0, c: 'a' as char, l: 0L, f: 0f, d: 0d]

        and: "and as the annotation is synthesized"
        def synthesized = named.synthesize(context.classLoader.loadClass("beside.Numbers"))
        [b: synthesized.b(), s: synthesized.s(), c: synthesized.c(), l: synthesized.l(), f: synthesized.f(), d: synthesized.d()] == expected

        cleanup:
        context?.close()
    }

    private static Map<String, Object> numbers(AnnotationMetadata metadata) {
        return [
            b: metadata.getValue("beside.Numbers", "b", Byte).orElse(null),
            s: metadata.getValue("beside.Numbers", "s", Short).orElse(null),
            c: metadata.getValue("beside.Numbers", "c", Character).orElse(null),
            l: metadata.getValue("beside.Numbers", "l", Long).orElse(null),
            f: metadata.getValue("beside.Numbers", "f", Float).orElse(null),
            d: metadata.getValue("beside.Numbers", "d", Double).orElse(null)
        ]
    }

    private static Map<String, Object> arrays(AnnotationMetadata metadata) {
        return [
            first : metadata.getValue("beside.ByteFirst", "value", Byte).orElse(null),
            name  : metadata.stringValue("beside.ByteFirst", "name").orElse(null),
            bytes : metadata.getValue("beside.NumberArrays", "bytes", byte[]).orElse(null) as List,
            shorts: metadata.getValue("beside.NumberArrays", "shorts", short[]).orElse(null) as List,
            chars : metadata.getValue("beside.NumberArrays", "chars", char[]).orElse(null) as List,
            longs : metadata.getValue("beside.NumberArrays", "longs", long[]).orElse(null) as List
        ]
    }

    void "the default of a member is a constant"() {
        given:
        Map<CharSequence, Object> fromContext = null
        Map<CharSequence, Object> fromAnnotation = null
        visitor = { ClassElement element, VisitorContext visiting ->
            if (element.simpleName == "ConstantUser" && element.hasAnnotation("app.WithConstant")) {
                fromContext = visiting.getAnnotationDefaultValues("app.WithConstant")
                fromAnnotation = element.getAnnotation("app.WithConstant").defaultValues
            }
        }

        when:
        def definition = buildBeanDefinition("app", "ConstantUser", '''
import { Bean } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { annotation } from "micronaut";

const DEFAULT_NAME = "from-constant";

class Names {
    static readonly OTHER = "from-class";
}

class WithConstantMembers {
    name?: string = DEFAULT_NAME;
    other?: string = Names.OTHER;
    type?: string = MediaType.TEXT_PLAIN;
}
export const WithConstant = annotation(WithConstantMembers);

@WithConstant
@Bean
export class ConstantUser {
}
''')

        then:
        fromContext == [name: "from-constant", other: "from-class", type: "text/plain"]
        fromAnnotation == fromContext
        definition.getDefaultValue("app.WithConstant", "name", String).get() == "from-constant"
    }

    void "a member of an annotation is validated by the build"() {
        given:
        java('''
package beside;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface TimeOff {
    @Pattern(regexp = "^PT?[\\\\d]+[SMHD]{1}$", message = "invalid duration ({validatedValue})")
    String duration();

    @NotBlank
    String reason() default "none";
}
''')
        def errors = { String members ->
            buildErrors("app", """
import { TimeOff } from "java:beside";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Holiday {
    @TimeOff($members)
    name = "";
}
""")
        }

        expect:
        errors('{ duration: "PT1D" }') == []
        errors('{ duration: "junk" }').any { it.contains("@TimeOff.duration: invalid duration (junk)") }
        errors('{ duration: "PT1D", reason: "" }').any { it.contains("@TimeOff.reason: ") }
    }

    void "a constant that an annotation of Java declares is a value of a member, and one that the JavaScript reads"() {
        given:
        java('''
package marks;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
public @interface Reference {
    int WORLD = 4326;
    int EUROPE = 4258;
    String name = "reference";
    long[] KNOWN = {WORLD, EUROPE};

    int value();

    Kind kind() default Kind.FLAT;

    enum Kind {
        FLAT, ROUND
    }
}
''')
        ApplicationContext context = buildContext('''
import { Reference } from "java:marks";
import { Singleton } from "java:jakarta.inject";

@Singleton
@Reference({ value: Reference.EUROPE, kind: Reference.Kind.ROUND })
export class Place {
    @Reference(Reference.WORLD)
    read(): string {
        const known = Reference.EUROPE;
        return `${known} ${Reference.name} ${Reference.KNOWN[0]} ${Reference.Kind.FLAT}`;
    }
}
''')
        def definition = getBeanDefinition(context, "app.Place")

        expect:
        definition.intValue("marks.Reference", "value").asInt == 4258
        definition.stringValue("marks.Reference", "kind").get() == "ROUND"
        getBean(context, "app.Place").read() == "4258 reference 4326 FLAT"

        cleanup:
        context.close()
    }
}
