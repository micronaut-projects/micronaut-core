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
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.PropertySource
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.Generated
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.annotation.Order
import io.micronaut.core.annotation.Retainable
import io.micronaut.http.annotation.Get
import io.micronaut.inject.annotation.AnnotationRemapper
import io.micronaut.inject.ast.AnnotationElement
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.VisitorContext
import jakarta.inject.Named
import jakarta.inject.Singleton

import java.lang.annotation.ElementType
import java.lang.annotation.RetentionPolicy

/**
 * The members of annotations: the kinds of values a decorator gives them, the ones an annotation declared in TypeScript
 * has, and the annotations an annotation is marked with.
 */
class AnnotationMemberSpec extends AbstractElementInspectionSpec {

    private static final String NAMES = '''
package constants;

public final class MapperNames {
    public static final String PROPERTIES = "properties";
    public static final int MAX_RETRIES = 3;
    public static final String COMPUTED = new StringBuilder("later").toString();

    private MapperNames() {
    }
}
'''

    private AnnotationRemapper remapper

    @Override
    protected List<AnnotationRemapper> getLocalAnnotationRemappers(String packageName) {
        return remapper != null && remapper.packageName == packageName ? [remapper] : []
    }

    void "a constant of a Java class in a qualifier, a route and a number"() {
        given:
        java(NAMES)
        ApplicationContext context = buildContext('''
import { Order } from "java:io.micronaut.core.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { MapperNames } from "java:constants";

const BOOKS = "/books";

@Singleton
@Named(MapperNames.PROPERTIES)
export class PropertiesMapper {
    name(): string {
        return "properties";
    }
}

@Singleton
@Named("json")
export class JsonMapper extends PropertiesMapper {
    override name(): string {
        return "json";
    }
}

@Singleton
export class MapperService {
    constructor(@Named(MapperNames.PROPERTIES) private readonly mapper: PropertiesMapper) {
    }

    mapperName(): string {
        return this.mapper.name();
    }
}

@Controller(BOOKS)
@Order(MapperNames.MAX_RETRIES)
export class Mappers {
    static readonly LIST = "/list";

    @Get(MapperNames.PROPERTIES)
    properties(): string {
        return "properties";
    }

    @Get(Mappers.LIST)
    list(): string {
        return "list";
    }
}
''')
        def mappers = getBeanDefinition(context, "app.Mappers")

        expect:
        getBeanDefinition(context, "app.PropertiesMapper").stringValue(Named).get() == "properties"
        getBean(context, "app.PropertiesMapper", Qualifiers.byName("properties")).name() == "properties"
        getBean(context, "app.MapperService").mapperName() == "properties"
        mappers.intValue(Order).asInt == 3
        mappers.findMethod("properties").get().stringValue(Get).get() == "properties"
        mappers.findMethod("list").get().stringValue(Get).get() == "/list"

        cleanup:
        context.close()
    }

    void "a value the build cannot know is an error that names it"() {
        given:
        java(NAMES)

        expect: "a constant the class does not declare, by the TypeScript compiler"
        buildErrors("app", '''
import { Named, Singleton } from "java:jakarta.inject";
import { MapperNames } from "java:constants";

@Singleton
@Named(MapperNames.MISSING)
export class PropertiesMapper {
}
''').any { it.contains("source.ts(6,20): TS2339") && it.contains("MISSING") }

        and: "a nested type that does not exist"
        buildErrors("app", '''
import { Singleton } from "java:jakarta.inject";
import { Missing } from "java:constants";

@Singleton
export class Broken {
    constructor(missing: Missing) {
    }
}
''').any { it.contains("TS2305") && it.contains("Missing") }

        and: "a value that is computed when the class of the constant is loaded"
        buildErrors("app", '''
import { Named, Singleton } from "java:jakarta.inject";
import { MapperNames } from "java:constants";

@Singleton
@Named(MapperNames.COMPUTED)
export class PropertiesMapper {
}
''').any { it.contains("MapperNames.COMPUTED") && it.contains("value") && it.contains("Named") }

        and: "an expression that has to run to have a value"
        buildErrors("app", '''
import { Named, Singleton } from "java:jakarta.inject";

const PREFIX = "mapper";

@Singleton
@Named(String(PREFIX))
export class PropertiesMapper {
}
''').any { it.contains("source.ts") && it.contains("String(PREFIX)") }
    }

    void "a class where a member takes one"() {
        given:
        java('''
package serdes;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface CustomSerde {
    @Retention(RetentionPolicy.RUNTIME)
    @interface Serializable {
        Class<?> using() default Object.class;
    }
}
''', '''
package serdes;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface CustomSerializer {
    Class<?> using() default Object.class;
    Class<?>[] others() default {};
    String name() default "";
}
''')
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { String as JavaString } from "java:java.lang";
import { CustomSerde, CustomSerializer } from "java:serdes";

export class ReverseSerde {
    serialize(value: string): string {
        return value;
    }
}

@Introspected
export class Point {
    x = 0;
}

@Introspected
export class Place {
    other: Point | null = null;
    plain: Point | null = null;

    @CustomSerde.Serializable({ using: ReverseSerde })
    point: Point | null = null;

    @CustomSerializer({ using: JavaString, others: [ReverseSerde, Point], name: "custom" })
    custom: Point | null = null;

    constructor(@CustomSerializer({ using: ReverseSerde }) readonly made: string = "") {
    }
}
''')
        def introspection = getIntrospection(context, "app.Place")
        def property = { String name -> introspection.getRequiredProperty(name, Object) }

        expect:
        property("point").getAnnotation('serdes.CustomSerde$Serializable').annotationClassValue("using").get().name == "app.ReverseSerde"
        property("custom").getAnnotation("serdes.CustomSerializer").annotationClassValue("using").get().name == "java.lang.String"
        property("custom").getAnnotation("serdes.CustomSerializer").annotationClassValues("others")*.name == ["app.ReverseSerde", "app.Point"]
        property("custom").stringValue("serdes.CustomSerializer", "name").get() == "custom"
        property("made").getAnnotation("serdes.CustomSerializer").annotationClassValue("using").get().name == "app.ReverseSerde"
        introspection.constructorArguments[0].annotationMetadata.getAnnotation("serdes.CustomSerializer").annotationClassValue("using").get().name == "app.ReverseSerde"
        !property("plain").hasAnnotation("serdes.CustomSerializer")
        !property("plain").hasAnnotation('serdes.CustomSerde$Serializable')

        cleanup:
        context.close()
    }

    void "a value of every kind a member can have"() {
        given:
        java('''
package kinds;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Kinds {
    boolean flag() default false;
    byte small() default 0;
    char letter() default ' ';
    double wide() default 0;
    float narrow() default 0;
    int whole() default 0;
    long large() default 0;
    short brief() default 0;
    boolean[] flags() default {};
    byte[] smalls() default {};
    char[] letters() default {};
    double[] wides() default {};
    float[] narrows() default {};
    int[] wholes() default {};
    long[] larges() default {};
    short[] briefs() default {};
    String text() default "";
    String[] texts() default {};
    Class<?> type() default Object.class;
    Class<?>[] types() default {};
    Level level() default Level.LOW;
    Level[] levels() default {};

    enum Level {
        LOW, HIGH
    }
}
''')
        def annotation = null

        expect:
        inspect('''
import { Integer, String as JavaString } from "java:java.lang";
import { Kinds } from "java:kinds";

@Kinds({
    flag: true, small: 42, letter: "A", wide: 3.14, narrow: 2.71, whole: 100, large: 1000, brief: 10,
    flags: [true, false], smalls: [1, 2, 3], letters: ["A", "B", "C"], wides: [1.1, 2.2], narrows: [1.1, 2.2],
    wholes: [10, 20, 30], larges: [100, 200], briefs: [1, 2, 3], text: "test", texts: ["hello", "world"],
    type: JavaString, types: [JavaString, Integer], level: Kinds.Level.HIGH, levels: [Kinds.Level.LOW, Kinds.Level.HIGH]
})
export class Marked {
}
''') { type ->
            annotation = type("Marked").getAnnotation("kinds.Kinds")
            assert annotation.booleanValue("flag").get()
            assert annotation.byteValue("small").get() == 42
            assert annotation.charValue("letter").get() == 'A' as char
            assert annotation.doubleValue("wide").asDouble == 3.14d
            assert annotation.floatValue("narrow").get() == 2.71f
            assert annotation.intValue("whole").asInt == 100
            assert annotation.longValue("large").asLong == 1000L
            assert annotation.shortValue("brief").get() == 10
            assert annotation.booleanValues("flags") == [true, false] as boolean[]
            assert annotation.byteValues("smalls") == [1, 2, 3] as byte[]
            assert annotation.charValues("letters") == ['A', 'B', 'C'] as char[]
            assert annotation.doubleValues("wides") == [1.1, 2.2] as double[]
            assert annotation.floatValues("narrows") == [1.1f, 2.2f] as float[]
            assert annotation.intValues("wholes") == [10, 20, 30] as int[]
            assert annotation.longValues("larges") == [100L, 200L] as long[]
            assert annotation.shortValues("briefs") == [1, 2, 3] as short[]
            assert annotation.stringValue("text").get() == "test"
            assert annotation.stringValues("texts") == ["hello", "world"] as String[]
            assert annotation.annotationClassValue("type").get().name == "java.lang.String"
            assert annotation.annotationClassValues("types")*.name == ["java.lang.String", "java.lang.Integer"]
            assert annotation.stringValue("level").get() == "HIGH"
            assert annotation.stringValues("levels") == ["LOW", "HIGH"] as String[]
        }

        and: "a number that its type cannot hold, and a number or several characters for one character"
        ["narrows: [1e100]", "smalls: [300]", "whole: 0.5", 'letters: ["AB"]'].each { String written ->
            assert buildErrors("app", """
import { Kinds } from "java:kinds";

@Kinds({ $written })
export class Marked {
}
""").any { it.contains(written.substring(0, written.indexOf(':'))) && it.contains("Kinds") }
        }
        buildErrors("app", '''
import { Kinds } from "java:kinds";

@Kinds({ letters: [1, 2] })
export class Marked {
}
''').any { it.contains("source.ts(4,20): TS2769") }
    }

    void "the defaults of the members of an annotation declared in TypeScript"() {
        given:
        ApplicationContext context = buildContext('''
import { Class, String as JavaString } from "java:java.lang";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { JavaClassLiteral, int } from "micronaut";

export enum Colour {
    RED = "red",
    GREEN = "green"
}

export class Target {
}

class ShapesMembers {
    colour?: Colour = Colour.GREEN;
    builtin?: JavaClassLiteral = JavaString;
    colours?: Colour[] = [Colour.RED, Colour.GREEN];
    classes?: JavaClassLiteral[] = [Target, JavaString];
    label?: string = "Call(foo)";
    count?: int = 5;
    tags?: string[] = ["a", "b"];
}
export const Shapes = annotation(ShapesMembers);

@Singleton
@Shapes
export class Defaulted {
}

@Singleton
@Shapes({ colour: Colour.RED })
export class Red {
}
''')
        Class<?> shapes = context.classLoader.loadClass("app.Shapes")

        expect:
        (shapes.getMethod("colour").defaultValue as Enum).name() == "GREEN"
        shapes.getMethod("builtin").defaultValue == String
        (shapes.getMethod("colours").defaultValue as Enum[])*.name() == ["RED", "GREEN"]
        (shapes.getMethod("classes").defaultValue as Class[])*.name == ["app.Target", "java.lang.String"]
        shapes.getMethod("label").defaultValue == "Call(foo)"
        shapes.getMethod("count").defaultValue == 5
        shapes.getMethod("tags").defaultValue == ["a", "b"] as String[]
        getBeanDefinition(context, "app.Defaulted").getAnnotation("app.Shapes").defaultValues["colour"] == "GREEN"
        getBeanDefinition(context, "app.Red").stringValue("app.Shapes", "colour").get() == "RED"

        cleanup:
        context.close()
    }

    void "a default that is computed is refused"() {
        expect:
        buildErrors("app", '''
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

class ShapesMembers {
    unreadable?: int = "ab".length;
}
export const Shapes = annotation(ShapesMembers);

@Singleton
@Shapes({ unreadable: 7 })
export class Used {
}
''').any { it.contains('"ab".length') }
    }

    void "what an annotation says of itself: its members, whether it is inherited, its targets and its container"() {
        expect:
        inspect('''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { ElementType, Inherited, Repeatable, Target as JavaTarget } from "java:java.lang.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { JavaClassLiteral, int } from "micronaut";

export enum Colour {
    RED = "red",
    GREEN = "green"
}

export class Target {
}

class MyMembers {
    declare name: string;

    @NonBinding
    description?: string = "";

    priority?: int = 5;
    classValue?: JavaClassLiteral = Target;
    enumValue?: Colour = Colour.GREEN;
    tags?: string[] = ["a", "b"];
}
export const My = annotation(MyMembers);

export const Heritable = annotation(Inherited);
export const Plain = annotation();

@JavaTarget([ElementType.TYPE, ElementType.METHOD])
class TargetedMembers {
}
export const Targeted = annotation(TargetedMembers);

class AuditsMembers {
    declare value: (typeof Audit)[];
}
export const Audits = annotation(AuditsMembers);

@Repeatable(Audits)
class AuditMembers {
    declare value: string;
}
export const Audit = annotation(AuditMembers);

@Singleton
@My({ name: "bean" })
export class Used {
}
''') { type, VisitorContext context ->
            def annotation = { String name -> (AnnotationElement) context.getClassElement(name).get() }
            assert annotation("app.Heritable").isInherited()
            assert !annotation("app.Plain").isInherited()
            assert annotation(Introspected.name).isInherited()
            assert !annotation(Singleton.name).isInherited()
            assert annotation("app.Targeted").targets == EnumSet.of(ElementType.TYPE, ElementType.METHOD)
            assert annotation("app.Plain").targets == AnnotationElement.DEFAULT_TARGETS
            assert annotation("app.Audit").repeatableContainer == Optional.of("app.Audits")
            assert annotation("app.Plain").repeatableContainer == Optional.empty()
            ["app.My", "app.Plain", "app.Audit"].each { assert annotation(it).retentionPolicy == RetentionPolicy.RUNTIME }
            assert annotation(Generated.name).retentionPolicy == RetentionPolicy.CLASS
            assert annotation(Property.name).repeatableContainer == Optional.of(PropertySource.name)

            def members = annotation("app.My").members
            assert members*.name == ["name", "description", "priority", "classValue", "enumValue", "tags"]
            assert members.every { it.declaringType.name == "app.My" }
            assert members*.type*.name == ["java.lang.String", "java.lang.String", "int", "java.lang.Class", "app.Colour", "java.lang.String"]
            assert members[5].type.isArray()
            assert members[5].isArray() && members[5].arrayDimensions == 1
            assert members[2].isPrimitive() && !members[0].isPrimitive()
            assert members[0].defaultValue == Optional.empty()
            assert members[1].defaultValue == Optional.of("")
            assert members[2].defaultValue == Optional.of(5)
            assert members[4].defaultValue == Optional.of("GREEN")
            assert (members[5].defaultValue.get() as List) == ["a", "b"]
            assert members.findAll { it.hasAnnotation("io.micronaut.context.annotation.NonBinding") }*.name == ["description"]
            assert annotation("app.Plain").members.isEmpty()
        }
    }

    void "an annotation a Java type declares inside itself, on a class, a method, a field and a parameter"() {
        given:
        java('''
package markers;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER})
public @interface OuterMarker {
    String value() default "";

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER})
    @interface Tagged {
        String value() default "";
        int priority() default 0;
    }

    enum Level {
        LOW, HIGH
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER})
    @interface Plain {
    }
}
''', '''
package markers;

public final class OuterHost {
    private OuterHost() {
    }

    public static String describe() {
        return "outer";
    }

    public static class Inner {
        private final String name;

        public Inner(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }
    }

    public enum Mode {
        FAST, SLOW
    }

    public interface Contract {
        String describe();
    }

    public static class Builder {
        private String name;

        public static Builder create() {
            return new Builder();
        }

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Inner build() {
            return new Inner(name);
        }

        public enum Stage {
            INITIAL, FINAL
        }
    }
}
''')
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Map as JavaMap } from "java:java.util";
import { OuterHost, OuterMarker } from "java:markers";

@Singleton
@OuterMarker("outer")
@OuterMarker.Plain
@OuterMarker.Tagged({ value: "command", priority: 3 })
export class Command implements OuterHost.Contract {
    @Executable
    @OuterMarker.Tagged({ value: "method", priority: 2 })
    run(@OuterMarker.Plain @OuterMarker.Tagged("parameter") argument: string): string {
        return `${argument} ${OuterMarker.Level.HIGH.name()}:${OuterMarker.Level.LOW.name()}`;
    }

    describe(): string {
        return "contract";
    }

    @Executable
    flip(mode: OuterHost.Mode): OuterHost.Mode {
        return mode === OuterHost.Mode.FAST ? OuterHost.Mode.SLOW : OuterHost.Mode.FAST;
    }

    @Executable
    built(): string {
        return [OuterHost.describe(), new OuterHost.Inner("attribute").getName(), OuterHost.Builder.create().name("built").build().getName(),
            OuterHost.Builder.Stage.FINAL.name()].join(" ");
    }

    @Executable
    entry(): JavaMap.Entry<string, string> {
        return JavaMap.entry("key", "value");
    }
}

@Introspected
export class Labelled {
    @OuterMarker.Tagged({ value: "field", priority: 1 })
    label: string = "label";
}
''')
        def definition = getBeanDefinition(context, "app.Command")
        def command = getBean(context, "app.Command")
        def run = definition.getRequiredMethod("run", String)
        def label = getIntrospection(context, "app.Labelled").getRequiredProperty("label", String)
        Class mode = context.classLoader.loadClass('markers.OuterHost$Mode')
        String tagged = 'markers.OuterMarker$Tagged'

        expect:
        definition.stringValue("markers.OuterMarker").get() == "outer"
        definition.stringValue(tagged).get() == "command"
        definition.intValue(tagged, "priority").asInt == 3
        definition.hasAnnotation('markers.OuterMarker$Plain')
        run.stringValue(tagged).get() == "method"
        run.intValue(tagged, "priority").asInt == 2
        run.arguments[0].annotationMetadata.hasAnnotation('markers.OuterMarker$Plain')
        run.arguments[0].annotationMetadata.stringValue(tagged).get() == "parameter"
        label.stringValue(tagged).get() == "field"
        label.intValue(tagged, "priority").asInt == 1

        and: "a nested class, interface and enum in an expression and in a signature"
        command.run("ok") == "ok HIGH:LOW"
        context.classLoader.loadClass('markers.OuterHost$Contract').isInstance(command)
        command.describe() == "contract"
        definition.getRequiredMethod("flip", mode).returnType.type == mode
        command.flip(Enum.valueOf(mode, "FAST")).name() == "SLOW"
        command.built() == "outer attribute built FINAL"
        definition.getRequiredMethod("entry").returnType.type == Map.Entry
        command.entry().key == "key"

        cleanup:
        context.close()
    }

    void "an annotation that TypeScript declares is a class where a Java method takes one"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import type { AnnotationMetadata } from "java:io.micronaut.core.annotation";
import { Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

export const Cylinders = annotation<{ value: int }>(Qualifier);
export const Other = annotation();

@Singleton
@Cylinders(8)
export class V8Engine {
}

@Singleton
export class Engines {
    @Executable
    isAnnotated(metadata: AnnotationMetadata): boolean {
        return metadata.hasAnnotation(Cylinders) && !metadata.hasAnnotation(Other);
    }
}
''')

        expect:
        getBean(context, "app.Engines").isAnnotated(getBeanDefinition(context, "app.V8Engine").annotationMetadata)

        cleanup:
        context.close()
    }

    void "an annotation of an annotation is a stereotype with its values, also one that has no @Target"() {
        given:
        java('''
package metas;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface OuterAnn {
    String value();
    int number();
}
''', '''
package metas;

import java.lang.annotation.*;

@OuterAnn(value = "stereo", number = 99)
@Retention(RetentionPolicy.RUNTIME)
public @interface InnerAnn {
}
''')
        def definitions = buildBeanDefinitions("app", '''
import { Singleton } from "java:jakarta.inject";
import { InnerAnn } from "java:metas";
import { annotation } from "micronaut";

export const ServiceBean = annotation(Singleton, InnerAnn);

@Singleton
@InnerAnn
export class Direct {
}

@ServiceBean
export class Impl {
}
''')
        AnnotationMetadata direct = definitions['$Direct$Definition'].annotationMetadata
        def impl = definitions['$Impl$Definition']

        expect:
        direct.hasDeclaredAnnotation("metas.InnerAnn")
        impl.singleton
        impl.hasDeclaredStereotype("app.ServiceBean")
        impl.getAnnotationNamesByStereotype(AnnotationUtil.SCOPE).contains(AnnotationUtil.SINGLETON)
        [direct, impl.annotationMetadata].each {
            assert it.hasStereotype("metas.OuterAnn")
            assert it.stringValue("metas.OuterAnn").get() == "stereo"
            assert it.intValue("metas.OuterAnn", "number").asInt == 99
        }
    }

    void "annotations in a container that is not repeatable retain what they are composed of"() {
        given:
        java('''
package retain;

import io.micronaut.core.annotation.Retainable;
import java.lang.annotation.*;

@Retainable
@Retention(RetentionPolicy.RUNTIME)
public @interface Limit {
    int min() default 0;
    int max() default 100;
}
''', '''
package retain;

import io.micronaut.context.annotation.AliasFor;
import java.lang.annotation.*;

@Limit(min = 1)
@Retention(RetentionPolicy.RUNTIME)
public @interface Bundled {
    @AliasFor(annotation = Limit.class, member = "min", applyDefault = true)
    int min() default 1;

    @Retention(RetentionPolicy.RUNTIME)
    @interface List {
        Bundled[] value();
    }
}
''')
        def definition = buildBeanDefinition("app", "Test", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Bundled } from "java:retain";

@Singleton
export class Test {
    @Bundled.List([Bundled({ min: 3 }), Bundled({ min: 7 })])
    @Executable
    bundled(): string {
        return "";
    }
}
''')
        def bundled = definition.getRequiredMethod("bundled").annotationMetadata.getAnnotation('retain.Bundled$List').getAnnotations("value")

        expect:
        bundled*.values == [[min: 3], [min: 7]]
        bundled.collect { it.stereotypes*.annotationName } == [["retain.Limit"]] * 2
        bundled.collect { it.stereotypes*.values } == [[[min: 3]], [[min: 7]]]
    }

    void "and where a remapper set what they are composed of"() {
        given:
        java('''
package retained;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.ANNOTATION_TYPE)
public @interface Contract {
}
''', '''
package retained;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Contract
public @interface Required {
}
''', '''
package retained;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Contract
@Required
public @interface Contracted {
    String message() default "contracted";

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface List {
        Contracted[] value();
    }
}
''')
        remapper = new AnnotationRemapper() {
            @Override
            String getPackageName() {
                return "retained"
            }

            @Override
            List<AnnotationValue<?>> remap(AnnotationValue<?> annotation, VisitorContext visitorContext) {
                if (annotation.annotationName == "retained.Contract") {
                    return [annotation.mutate().stereotype(AnnotationValue.builder(Retainable).build()).build()]
                }
                def contained = annotation.getAnnotations(AnnotationMetadata.VALUE_MEMBER)
                if (contained.isEmpty()) {
                    return [annotation]
                }
                AnnotationValue<?>[] rewritten = contained.collect { value ->
                    def builder = value.mutate()
                    def element = visitorContext.getClassElement(value.annotationName).get()
                    builder.stereotype(element.annotationMetadata.getAnnotation("retained.Contract"))
                    element.getAnnotationNamesByStereotype("retained.Contract").each { String name ->
                        element.getAnnotationValuesByName(name).each { builder.stereotype(it) }
                    }
                    return builder.build()
                }
                return [annotation.mutate().member(AnnotationMetadata.VALUE_MEMBER, rewritten).build()]
            }
        }
        def definition = buildBeanDefinition("app", "Test", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Contracted } from "java:retained";

@Singleton
export class Test {
    @Contracted.List([Contracted({ message: "first" }), Contracted({ message: "second" })])
    @Executable
    bundled(): string {
        return "";
    }
}
''')
        def bundled = definition.getRequiredMethod("bundled").annotationMetadata.getAnnotation('retained.Contracted$List').getAnnotations("value")

        expect:
        bundled*.values == [[message: "first"], [message: "second"]]
        bundled.every { it.stereotypes*.annotationName.toSet() == ["retained.Contract", "retained.Required"] as Set }
        bundled.every { value -> value.stereotypes.find { it.annotationName == "retained.Required" }.stereotypes*.annotationName == ["retained.Contract"] }
    }

    void "an annotation that is bound to a name is not dropped"() {
        when: "a decorator that a constant holds"
        def errors = buildErrors("app", '''
import { Named, Singleton } from "java:jakarta.inject";

const ALIAS = Named("mapper");

@Singleton
export class PropertiesMapper {
    constructor(@ALIAS readonly value: string) {
    }
}
''')

        then:
        errors.any { it.contains("ALIAS") }
    }

    void "a member is given the constant of its own name"() {
        given:
        ApplicationContext context = buildContext([
            "app/constants.ts": '''
export const uri = "/there";
export const produces = "text/plain";
export class Shelf {
}
''',
            "app/books.ts": '''
import { Order } from "java:io.micronaut.core.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { NotBlank as title } from "java:jakarta.validation.constraints";
import { annotated, annotation } from "micronaut";
import type { JavaClass, int } from "micronaut";
import { Shelf as shelf, produces, uri } from "./constants";

export const Marked = annotation<{ rank: int; open: boolean; shelf: JavaClass }>();

const value = -5;
const rank = 3;
const open = true;

export interface Book {
    title: string;
}
annotated<Book>({ title });

@Controller("/books")
@Order({ value })
export class Books {
    @Get({ uri, produces })
    @Marked({ rank, open, shelf })
    find(): Book {
        return { title: "It" };
    }
}
'''])
        def definition = getBeanDefinition(context, "app.Books")
        def find = definition.getRequiredMethod("find")

        expect: "the annotation has what it has where the name is written twice"
        find.stringValue(Get, "uri").get() == "/there"
        find.stringValue(Get, "produces").get() == "text/plain"
        definition.intValue(Order).asInt == -5
        find.intValue("app.Marked", "rank").asInt == 3
        find.booleanValue("app.Marked", "open").get()
        find.stringValue("app.Marked", "shelf").get() == "app.Shelf"

        and: "the property of an interface, whose annotation the module imports by the name of the property"
        getIntrospection(context, "app.Book").getRequiredProperty("title", String).getAnnotationValuesByName("jakarta.validation.constraints.NotBlank").size() == 1

        cleanup:
        context.close()
    }
}
