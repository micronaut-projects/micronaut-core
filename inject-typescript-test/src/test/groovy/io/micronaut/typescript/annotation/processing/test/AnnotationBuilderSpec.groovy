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

import io.micronaut.core.annotation.AnnotationBuilder
import io.micronaut.core.annotation.AnnotationBuilderRegistry
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.AnnotationValueProvider
import io.micronaut.core.convert.ConversionService
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.Element
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Singles
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Trace
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Traced

/**
 * The builders of annotations that {@code @RegisterAnnotations} and visitors ask for, of annotations TypeScript declares
 * and of those of the class path.
 */
class AnnotationBuilderSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''
import { Singles } from "java:io.micronaut.typescript.annotation.processing.test.fixture.annotations";
import { RegisterAnnotations } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";
import type { int, JavaClassLiteral, long } from "micronaut";

export enum Shade {
    Light = "light",
    Dark = "dark"
}

class TagMembers {
    value?: string = "none";
    weight?: int = 1;
}
export const Tag = annotation(TagMembers);

class SampleMembers {
    declare name: string;
    count?: int = 3;
    big?: long = 4;
    flag?: boolean = true;
    ratio?: number = 0.5;
    type?: JavaClassLiteral = Object;
    types?: JavaClassLiteral[] = [String];
    shade?: Shade = Shade.Dark;
    shades?: Shade[] = [Shade.Light];
    names?: string[] = ["a", "b"];
    numbers?: int[] = [1, 2];
    tag?: typeof Tag = Tag("default");
    tags?: (typeof Tag)[] = [Tag("one")];
}
export const Sample = annotation(SampleMembers);

@RegisterAnnotations([Sample, Tag, Singles])
export class Holder {
}
'''

    private List<String> registered = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (element.packageName == "noorigin") {
                    try {
                        context.registerAnnotationBuilder(context.getClassElement("jakarta.inject.Named").get())
                    } catch (IllegalArgumentException e) {
                        registered << e.message
                    }
                } else {
                    register(element, element, context)
                }
            }

            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                register(element, element.owningType, context)
            }

            @Override
            void visitField(FieldElement element, VisitorContext context) {
                register(element, element.owningType, context)
            }
        }]
    }

    void "the builder of an annotation that TypeScript declares makes one"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", SOURCE)
        AnnotationBuilder builder = builder(classLoader, "app.Holder", "app.Sample")
        Class<?> shade = classLoader.loadClass("app.Shade")

        when:
        def sample = builder.build([name: "n", count: "7", shade: "LIGHT", type: "java.lang.Long", names: "p,q", numbers: [3, "4"], shades: ["DARK", "LIGHT"]])

        then:
        builder.annotationType() == classLoader.loadClass("app.Sample")
        sample.annotationType() == classLoader.loadClass("app.Sample")
        sample.name() == "n"
        sample.count() == 7
        sample.big() == 4L
        sample.flag()
        sample.ratio() == 0.5d
        sample.type() == Long
        sample.types() == [String] as Class[]
        shade.isInstance(sample.shade())
        sample.shade().name() == "LIGHT"
        sample.shades()*.name() == ["DARK", "LIGHT"]
        sample.names() == ["p", "q"] as String[]
        sample.numbers() == [3, 4] as int[]
    }

    void "the builder of an annotation of Java has members of every kind"() {
        given:
        AnnotationBuilder builder = builder(buildTypeScriptClassLoader("app", SOURCE), "app.Holder", Singles.name)
        Singles built = builder.build([aByte: "1", aChar: "x", aFloat: 1.5, aShort: 2])

        expect:
        built.aByte() == (byte) 1
        built.aChar() == (char) 'x'
        built.aFloat() == 1.5f
        built.aShort() == (short) 2
        built.aLong() == 0L
        built.aClass() == Object
    }

    void "arrays are copied and the annotation value has the members"() {
        given:
        AnnotationBuilder builder = builder(buildTypeScriptClassLoader("app", SOURCE), "app.Holder", "app.Sample")
        def sample = builder.build([name: "n"])
        sample.names()[0] = "changed"
        AnnotationValue<?> value = ((AnnotationValueProvider) sample).annotationValue()

        expect:
        sample.names() == ["a", "b"] as String[]
        value.annotationName == "app.Sample"
        value.stringValue("name").get() == "n"
        value.intValue("count").asInt == 3
        value.stringValues("names") == ["a", "b"] as String[]
        value.annotationClassValue("type").get().name == "java.lang.Object"
        value.stringValue("shade").get() == "DARK"
        value.toString() == sample.toString()

        when:
        Map<String, Object> members = builder.toMap(sample)
        members.names[0] = "changed"
        members.numbers[0] = 42
        members.tags[0] = null

        then:
        sample.names() == ["a", "b"] as String[]
        sample.numbers() == [1, 2] as int[]
        sample.tags()*.value() == ["one"]
        builder.toMap(sample).names == ["a", "b"] as String[]
        !builder.toMap(sample).names.is(members.names)
    }

    void "an annotation that is built is equal to one of the JVM"() {
        given:
        // the Java type of a TypeScript class has no annotations, so the one of the JVM is on a Java interface
        AnnotationBuilder builder = builder(buildTypeScriptClassLoader("app", '''
import { Trace } from "java:io.micronaut.typescript.annotation.processing.test.fixture.annotations";
import { RegisterAnnotations } from "java:io.micronaut.core.annotation";

@RegisterAnnotations(Trace)
export class Holder {
}
'''), "app.Holder", Trace.name)
        Trace jvm = Traced.getAnnotation(Trace)
        Trace built = builder.build([type: Traced, types: Traced, something: true])
        Trace other = builder.build([type: Traced, types: Traced])

        expect:
        built == jvm
        jvm == built
        built != other
        other != built
        built != "not an annotation"
        built.hashCode() == jvm.hashCode()
        builder.build(builder.toMap(jvm)) == jvm
    }

    void "the members of an annotation are read as typed values"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", SOURCE)
        AnnotationBuilder builder = builder(classLoader, "app.Holder", "app.Sample")
        AnnotationBuilder tag = AnnotationBuilderSpec.builder(classLoader, "app.Holder", "app.Tag")
        Class<?> tagType = classLoader.loadClass("app.Tag")
        Class<?> shade = classLoader.loadClass("app.Shade")

        when:
        Map<String, Object> members = builder.toMap(builder.build([name: "n", shades: ["DARK"], tags: [tag.build([value: "t1"]), tag.build([value: "t2"])]]))

        then:
        members.keySet() as List == ["name", "count", "big", "flag", "ratio", "type", "types", "shade", "shades", "names", "numbers", "tag", "tags"]
        members.name == "n"
        members.count.equals(3)
        members.big.equals(4L)
        members.type == Object
        members.types.class == Class[]
        shade.isInstance(members.shade)
        members.shade.name() == "DARK"
        members.shades.class == shade.arrayType()
        members.shades*.name() == ["DARK"]
        members.names.class == String[]
        members.numbers.class == int[]
        tagType.isInstance(members.tag)
        members.tag.value() == "default"
        members.tags.class == tagType.arrayType()
        members.tags*.value() == ["t1", "t2"]

        when: "from a value, with the defaults"
        members = builder.toMap(AnnotationValue.builder("app.Sample").member("name", "v").member("shade", "LIGHT")
            .member("tag", AnnotationValue.builder("app.Tag").member("value", "nested").build()).build(), ConversionService.SHARED)

        then:
        members.name == "v"
        members.count == 3
        members.shade.name() == "LIGHT"
        members.tag.value() == "nested"
        members.tag.weight() == 1
        members.tags*.value() == ["one"]
    }

    void "the annotations that are members get a builder"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { RegisterAnnotations } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";
import type { int } from "micronaut";

class LeafMembers {
    value?: int = 7;
}
export const Leaf = annotation(LeafMembers);

class InnerMembers {
    declare name: string;
    leaves?: (typeof Leaf)[] = [Leaf];
}
export const Inner = annotation(InnerMembers);

export const Outer = annotation<{ value: (typeof Inner)[] }>();

@RegisterAnnotations(Outer)
export class Holder {
}
''')
        AnnotationBuilder outer = builder(classLoader, "app.Holder", "app.Outer")
        AnnotationBuilder inner = builder(classLoader, "app.Holder", "app.Inner")
        AnnotationBuilder leaf = builder(classLoader, "app.Holder", "app.Leaf")
        def built = outer.build([value: [inner.build([name: "a", leaves: [leaf.build([value: 1]), leaf.build([value: 2])]]), inner.build([name: "b"])]])
        Map<String, Object> members = outer.toMap(built)

        expect:
        built.value()*.name() == ["a", "b"]
        built.value()[0].leaves()*.value() == [1, 2]
        built.value()[1].leaves()*.value() == [7]
        members.value.class == inner.annotationType().arrayType()
        inner.toMap(members.value[0]).leaves.class == leaf.annotationType().arrayType()
        leaf.toMap(members.value[1].leaves()[0]) == [value: 7]
    }

    void "a visitor registers the builder of an annotation of TypeScript and of a library, once for each owner"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("visitortest", '''
import { Executable, Requirements, Requires } from "java:io.micronaut.context.annotation";
import { Inject, Named, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

export const WantsBuilder = annotation();

@WantsBuilder
class CustomMembers {
    value?: string = "none";
    weight?: int = 1;
}
export const Custom = annotation(CustomMembers);

@Custom("first")
@Named("library")
@Requirements([Requires({ property: "a" }), Requires({ env: "b" })])
export class First {
}

@Custom("second")
@Singleton
export class Second {
    @Inject
    @Custom("field")
    field!: First;

    @Executable
    @Custom("method")
    method(): void {
    }
}
''')
        AnnotationBuilder first = builder(classLoader, "visitortest.First", "visitortest.Custom")
        AnnotationBuilder second = builder(classLoader, "visitortest.Second", "visitortest.Custom")
        AnnotationBuilder named = builder(classLoader, "visitortest.First", "jakarta.inject.Named")
        AnnotationBuilder requirements = builder(classLoader, "visitortest.First", "io.micronaut.context.annotation.Requirements")
        AnnotationBuilder requires = builder(classLoader, "visitortest.First", "io.micronaut.context.annotation.Requires")
        def built = requirements.build([value: [requires.build([property: "a"]), requires.build([env: ["b"]])]])

        expect:
        registered.count { it == "visitortest.Second:visitortest.Custom" } == 3
        first.toMap(first.build([value: "first"])) == [value: "first", weight: 1]
        second.build([:]).value() == "none"
        !hasBuilder(classLoader, "visitortest.First", "visitortest.WantsBuilder")

        and:
        named.toMap(named.build([value: "library"])) == [value: "library"]
        requires.annotationType().name == "io.micronaut.context.annotation.Requires"
        built.value()*.property() == ["a", ""]
        requirements.toMap(built).value.class == requires.annotationType().arrayType()
    }

    void "a registration needs an originating element"() {
        when:
        buildTypeScriptClassLoader("noorigin", "export class Holder {\n}\n")

        then:
        registered == ["The builder of the annotation [jakarta.inject.Named] needs an originating element"]
    }

    void "two annotations whose names flatten to the same name cannot have builders next to one class"() {
        given:
        java('''
package beside;

import java.lang.annotation.*;

public class Annotations {
    @Retention(RetentionPolicy.RUNTIME)
    public @interface A_B {
    }

    public static class A {
        @Retention(RetentionPolicy.RUNTIME)
        public @interface B {
        }
    }
}
''')

        expect:
        buildErrors("app", '''
import { Annotations } from "java:beside";
import { RegisterAnnotations } from "java:io.micronaut.core.annotation";

@RegisterAnnotations([Annotations.A_B, Annotations.A.B])
export class Holder {
}
''').any { it.contains('The annotation [beside.Annotations$A$B] cannot have a builder next to app.Holder: its name flattens to the same builder name as the annotation [beside.Annotations$A_B], which has one there') }
    }

    void "an annotation with a member of a type that is not public cannot have a builder"() {
        given:
        java('''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Exposed {
    Level level() default Level.LOW;
}

enum Level { LOW }
''')

        expect:
        buildErrors("app", '''
import { Exposed } from "java:beside";
import { RegisterAnnotations } from "java:io.micronaut.core.annotation";

@RegisterAnnotations(Exposed)
export class Holder {
}
''').any { it.startsWith("app/source.ts:6: ") && it.contains("The annotation [beside.Exposed] cannot have a builder: the type beside.Level is not public") }
    }

    private void register(Element element, ClassElement owner, VisitorContext context) {
        if (owner.packageName != "visitortest") {
            return
        }
        for (String name : element.declaredAnnotationNames) {
            ClassElement annotationType = context.getClassElement(name).orElse(null)
            if (annotationType != null && (name in ["jakarta.inject.Named", "io.micronaut.context.annotation.Requirements"] || annotationType.hasDeclaredAnnotation("visitortest.WantsBuilder"))) {
                context.registerAnnotationBuilder(annotationType, element)
                context.registerAnnotationBuilder(annotationType, element, element)
                registered << owner.name + ":" + name
            }
        }
    }

    private static AnnotationBuilder builder(ClassLoader classLoader, String holder, String annotation) {
        String name = holder + '$' + AnnotationBuilderRegistry.mangle(annotation) + AnnotationBuilderRegistry.BUILDER_SUFFIX
        return (AnnotationBuilder) classLoader.loadClass(name).getDeclaredConstructor().newInstance()
    }

    private static boolean hasBuilder(ClassLoader classLoader, String holder, String annotation) {
        try {
            builder(classLoader, holder, annotation)
            return true
        } catch (ClassNotFoundException ignored) {
            return false
        }
    }
}
