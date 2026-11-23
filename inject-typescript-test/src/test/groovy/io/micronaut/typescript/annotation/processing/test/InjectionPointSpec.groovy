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
import io.micronaut.context.exceptions.DependencyInjectionException
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationTransformer
import io.micronaut.inject.annotation.NamedAnnotationTransformer
import io.micronaut.inject.visitor.VisitorContext
import spock.lang.PendingFeature

/**
 * What a class asks for and how: values of the configuration, beans by a qualifier, what may be absent, what it
 * inherits.
 */
class InjectionPointSpec extends AbstractTypeScriptTypeElementSpec {

    private Map<String, AnnotationTransformer> transformers = [:]

    @Override
    protected List<AnnotationTransformer> getLocalAnnotationTransformers(String annotationName) {
        return transformers[annotationName] == null ? [] : [transformers[annotationName]]
    }

    private void autowired() {
        java('''
package beside;

import io.micronaut.context.annotation.AliasFor;
import io.micronaut.core.annotation.AnnotationUtil;
import jakarta.inject.Inject;
import java.lang.annotation.*;

@Retention(RetentionPolicy.SOURCE)
@Target({ElementType.ANNOTATION_TYPE, ElementType.FIELD, ElementType.METHOD})
public @interface Autowired {
    @AliasFor(annotation = Inject.class, member = AnnotationUtil.MEMBER_REQUIRED)
    boolean required() default true;
}
''')
        transformers["beside.Autowired"] = new NamedAnnotationTransformer() {
            @Override
            String getName() {
                return "beside.Autowired"
            }

            @Override
            List<AnnotationValue<?>> transform(AnnotationValue annotation, VisitorContext visitorContext) {
                def builder = AnnotationValue.builder(AnnotationUtil.INJECT)
                annotation.booleanValue(AnnotationUtil.MEMBER_REQUIRED).ifPresent { builder.member(AnnotationUtil.MEMBER_REQUIRED, it) }
                return [builder.build()]
            }
        }
    }

    private static final String AUTOWIRED = '''
import { Autowired } from "java:beside";
import { Inject, Singleton } from "java:jakarta.inject";

@Singleton
export class Present {
    name(): string {
        return "injected";
    }
}

export class Missing {
    name(): string {
        return "missing";
    }
}

'''

    @PendingFeature(reason = "The Java type of a class is written by the annotations as they are written, before a transformer makes one an injection")
    void "an annotation that is transformed to an injection injects a method, which is optional if it says so: #declaration"() {
        given:
        autowired()
        ApplicationContext context = buildContext(AUTOWIRED + '''
@Singleton
export class Test {
    private value = "unchanged";

    DECLARATION

    read(): string {
        return this.value;
    }
}
'''.replace("DECLARATION", declaration))
        String read
        try {
            read = getBean(context, "app.Test").read()
        } catch (DependencyInjectionException ignored) {
            read = "refused"
        }

        expect:
        read == expected

        cleanup:
        context.close()

        where:
        declaration                                                                                                                           | expected
        '@Autowired setValue(value: Present): void { this.value = value.name(); }'                                                            | "injected"
        '@Autowired setValue(value: Missing): void { this.value = value.name(); }'                                                            | "refused"
        '@Autowired({ required: false }) setValue(value: Present): void { this.value = value.name(); }'                                       | "injected"
        '@Autowired({ required: false }) setValue(value: Missing): void { this.value = value.name(); }'                                       | "unchanged"
        '@Autowired({ required: false }) setValues(present: Present, value: Missing): void { this.value = value.name(); }'                    | "unchanged"
    }

    @PendingFeature(reason = "The Java type of a class is written by the annotations as they are written, before a transformer makes one an injection")
    void "an annotation that is transformed to an injection injects a field, which is optional if it says so: #declaration"() {
        given:
        autowired()
        ApplicationContext context = buildContext(AUTOWIRED + '''
@Singleton
export class Test {
    DECLARATION

    read(): string {
        return this.value === null ? "null" : this.value.name();
    }
}
'''.replace("DECLARATION", declaration))
        String read
        try {
            read = getBean(context, "app.Test").read()
        } catch (DependencyInjectionException ignored) {
            read = "refused"
        }

        expect:
        read == expected

        cleanup:
        context.close()

        where:
        declaration                                                                  | expected
        '@Autowired value: Present | null = null;'                                   | "injected"
        '@Autowired value: Missing | null = null;'                                   | "refused"
        '@Autowired({ required: false }) value: Missing = new Missing();'            | "missing"
    }

    void "an injection that is not required is left out where a bean is missing"() {
        given:
        ApplicationContext context = buildContext('''
import { Inject, Singleton } from "java:jakarta.inject";

export class Missing {
    name(): string {
        return "missing";
    }
}

@Singleton
export class Present {
    name(): string {
        return "present";
    }
}

@Singleton
export class Test {
    @Inject value: Missing | null = null;
    private given = "unchanged";

    @Inject
    give(present: Present, missing: Missing | null): void {
        this.given = `${present.name()} ${missing}`;
    }

    read(): string {
        return `${this.value} ${this.given}`;
    }
}
''')

        expect: "which TypeScript says with a type that may be null"
        getBean(context, "app.Test").read() == "null present null"

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "The field of the Java type has a name of its own, and the definition sets the one of the source")
    void "an injected field has a name that is a word of Java"() {
        given:
        ApplicationContext context = buildContext('''
import { Property } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Test {
    @Property({ name: "a.number" })
    private int!: int;

    read(): int {
        return this.int;
    }
}
''', ["a.number": 3])

        expect:
        getBean(context, "app.Test").read() == 3

        cleanup:
        context.close()
    }

    void "values of the configuration in a constructor, in fields and in methods, with a default and as a map"() {
        given:
        ApplicationContext context = buildContext('''
import { Property } from "java:io.micronaut.context.annotation";
import { MapFormat } from "java:io.micronaut.core.convert.format";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class ByConstructor {
    constructor(@Property({ name: "my.map" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) private readonly values: Map<string, string>,
                @Property({ name: "my.string" }) private readonly text: string,
                @Property({ name: "my.int" }) private readonly number: int,
                @Property({ name: "foo", defaultValue: "10" }) private readonly byDefault: int,
                @Property({ name: "my.nullable" }) private readonly absent: string | null) {
    }

    read(): string {
        return `${[...this.values].join(";")} ${this.text} ${this.number} ${this.byDefault} ${this.absent}`;
    }
}

@Singleton
export class ByField {
    @Property({ name: "my.map" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) private values!: Map<string, string>;
    @Property({ name: "my.map" }) private nested!: Record<string, unknown>;
    @Property({ name: "my.multi-value-map" }) private multiple!: Map<string, string[]>;
    @Property({ name: "my.string" }) @Inject private text!: string;
    @Property({ name: "my.int" }) private number!: int;
    @Inject @Property({ name: "foo", defaultValue: "10" }) private byDefault!: int;
    @Property({ name: "my.nullable" }) private absent: string | null = null;

    read(): string {
        return `${[...this.values].join(";")} ${this.text} ${this.number} ${this.byDefault} ${this.absent}`;
    }

    others(): string {
        return `${this.nested["one"]} ${this.multiple.get("one")?.join("+")} ${this.multiple.get("two")?.join("+")}`;
    }
}

@Singleton
export class ByMethod {
    private values = new Map<string, string>();
    private text = "";
    private number = 0;
    private byDefault = 0;
    private absent: string | null = "none";

    @Inject
    setValues(@Property({ name: "my.map" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) values: Map<string, string>): void {
        this.values = values;
    }

    @Inject
    setOthers(@Property({ name: "my.string" }) text: string, @Property({ name: "my.int" }) number: int, @Property({ name: "foo", defaultValue: "10" }) byDefault: int,
              @Property({ name: "my.nullable" }) absent: string | null): void {
        this.text = text;
        this.number = number;
        this.byDefault = byDefault;
        this.absent = absent;
    }

    read(): string {
        return `${[...this.values].join(";")} ${this.text} ${this.number} ${this.byDefault} ${this.absent}`;
    }
}

export class PropertyOnly {
    @Property({ name: "my.int" })
    number!: int;
}
''', ["my.string": "foo", "my.int": 10, "my.map.one": "one", "my.map.one.two": "two", "my.multi-value-map.one": ["one", "two", "three"], "my.multi-value-map.two": ["two"]])

        expect:
        ["ByConstructor", "ByField", "ByMethod"].every { getBean(context, "app." + it).read() == "one,one;one.two,two foo 10 10 null" }
        getBean(context, "app.ByField").others() == "one one+two+three two"

        and: "a class with nothing but such a field is a bean"
        getBean(context, "app.PropertyOnly").number == 10

        cleanup:
        context.close()
    }

    void "a map of the configuration has the entries without a value where its values may be null"() {
        given:
        Map<String, Object> properties = new LinkedHashMap<>(["my.nulls.present": "one"])
        properties["my.nulls.absent"] = null
        ApplicationContext context = buildContext('''
import { Property } from "java:io.micronaut.context.annotation";
import { MapFormat } from "java:io.micronaut.core.convert.format";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
    @Property({ name: "my.nulls" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) objects!: Map<string, unknown | null>;
    @Property({ name: "my.nulls" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) nonNull!: Map<string, object>;
    @Property({ name: "my.nulls" }) @MapFormat({ transformation: MapFormat.MapTransformation.FLAT }) strings!: Map<string, string>;
}
''', properties)
        def bean = getBean(context, "app.Test")

        expect:
        bean.nonNull == [present: "one"]
        bean.strings == [present: "one"]
        bean.objects.get("present") == "one"

        cleanup:
        context.close()
    }

    void "a value that may be absent: #properties"() {
        given:
        ApplicationContext context = buildContext('''
import { Property } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { OptionalDouble, OptionalInt, OptionalLong } from "java:java.util";
import type { int, JavaOptional, long } from "micronaut";

@Singleton
export class WithOptionals {
    @Property({ name: "string.prop" }) private text!: JavaOptional<string>;
    @Property({ name: "integer.prop" }) private optionalInt!: OptionalInt;
    @Property({ name: "long.prop" }) private optionalLong!: OptionalLong;
    @Property({ name: "double.prop" }) private optionalDouble!: OptionalDouble;
    @Property({ name: "integer.prop" }) private number: int | null = null;
    @Property({ name: "double.prop" }) private fraction: number | null = null;

    constructor(@Property({ name: "integer.prop" }) private readonly fromConstructor: OptionalInt,
                @Property({ name: "long.prop" }) private readonly longFromConstructor: long | null,
                @Property({ name: "double.prop" }) private readonly doubleFromConstructor: number | null) {
    }

    read(): string {
        return [this.text.isPresent() ? this.text.get() : "-", this.optionalInt.isPresent() ? this.optionalInt.getAsInt() : "-",
            this.optionalLong.isPresent() ? this.optionalLong.getAsLong() : "-", this.optionalDouble.isPresent() ? this.optionalDouble.getAsDouble() : "-",
            this.number ?? "-", this.fraction ?? "-", this.fromConstructor.isPresent() ? this.fromConstructor.getAsInt() : "-",
            this.longFromConstructor ?? "-", this.doubleFromConstructor ?? "-"].join(" ");
    }
}
''', properties)

        expect:
        getBean(context, "app.WithOptionals").read() == expected

        cleanup:
        context.close()

        where:
        properties                                                                                      | expected
        [:]                                                                                             | "- - - - - - - - -"
        ["long.prop": 4000000000L, "double.prop": "10.5", "integer.prop": "10", "string.prop": "good"]  | "good 10 4000000000 10.5 10 10.5 10 4000000000 10.5"
    }

    void "beans of an interface are injected as a list, in the constructor and by a method"() {
        given:
        ApplicationContext context = buildContext('''
import { Inject, Singleton } from "java:jakarta.inject";

export interface A {
    name(): string;
}

@Singleton
export class AImpl implements A {
    name(): string {
        return "one";
    }
}

@Singleton
export class AnotherImpl implements A {
    name(): string {
        return "another";
    }
}

@Singleton
export class B {
    private set: A[] = [];

    constructor(private readonly all: A[], private readonly first: AImpl) {
    }

    @Inject
    setAll(all: A[]): void {
        this.set = all;
    }

    names(): string {
        return `${this.all.map(a => a.name()).sort()} ${this.set.map(a => a.name()).sort()} ${this.all.includes(this.first)}`;
    }
}
''')
        BeanDefinition<?> definition = getBeanDefinition(context, "app.B")

        expect:
        getBean(context, "app.B").names() == "another,one another,one true"
        definition.constructor.arguments[0].type == List
        definition.constructor.arguments[0].typeParameters*.type*.name == ["app.A"]
        definition.injectedMethods.find { it.name == "setAll" }.arguments[0].typeParameters*.type*.name == ["app.A"]

        cleanup:
        context.close()
    }

    void "the parameter of an injected method has a qualifier"() {
        given:
        ApplicationContext context = buildContext('''
import { Inject, Named, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const One = annotation(Qualifier);

export interface A {
    name(): string;
}

@Singleton
export class OneA implements A {
    name(): string {
        return "one";
    }
}

@Singleton
export class TwoA implements A {
    name(): string {
        return "two";
    }
}

@Singleton
export class B {
    private names: string[] = [];

    @Inject
    setA(@One a: A): void {
        this.names.push(a.name());
    }

    @Inject
    setAnother(@Named("twoA") a: A): void {
        this.names.push(a.name());
    }

    read(): string {
        return this.names.join(" ");
    }
}
''')

        expect: "where no bean has the qualifier, the one named after it"
        getBean(context, "app.B").read() == "one two"
        getBeanDefinition(context, "app.B").injectedMethods*.arguments.collect { it[0].annotationMetadata.getAnnotationNameByStereotype(AnnotationUtil.QUALIFIER).get() } ==
            ["app.One", "jakarta.inject.Named"]

        cleanup:
        context.close()
    }

    void "injected fields and methods of an abstract superclass, which the definition says declares them"() {
        given:
        ApplicationContext context = buildContext('''
import { Inject, Singleton } from "java:jakarta.inject";

@Singleton
export class Bean {
    name(): string {
        return "bean";
    }
}

export abstract class Parent {
    @Inject protected a!: Bean;
    private another: Bean | null = null;

    @Inject
    injectPublic(bean: Bean): void {
        this.another = bean;
    }

    same(): boolean {
        return this.a === this.another;
    }
}

@Singleton
export class SubClass extends Parent {
}
''')
        BeanDefinition<?> definition = getBeanDefinition(context, "app.SubClass")
        def injected = definition.injectedMethods.findAll { it.name == "injectPublic" }

        expect:
        getBean(context, "app.SubClass").same()
        injected.size() == 1
        injected[0].declaringType.name == "app.Parent"

        cleanup:
        context.close()
    }

    void "a parameter that has a default is required all the same, unless it may be null"() {
        given:
        ApplicationContext context = buildContext('''
import { Inject, Singleton } from "java:jakarta.inject";
import { Property } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

export class Missing {
    name(): string {
        return "default";
    }
}

@Singleton
export class Optional {
    constructor(private readonly missing: Missing | null = new Missing(), private readonly other?: Missing,
                @Property({ name: "a.number" }) private readonly number: int | undefined = 7) {
    }

    read(): string {
        return `${this.missing?.name()} ${this.other?.name()} ${this.number}`;
    }
}

@Singleton
export class Required {
    constructor(private readonly missing: Missing = new Missing()) {
    }
}
''')
        def arguments = getBeanDefinition(context, "app.Optional").constructor.arguments

        expect: "Micronaut injects null, which is a value that a default of JavaScript does not replace"
        arguments*.isNullable() == [true, true, true]
        getBean(context, "app.Optional").read() == "undefined undefined null"

        when:
        getBean(context, "app.Required")

        then:
        def e = thrown(DependencyInjectionException)
        e.cause instanceof NoSuchBeanException

        cleanup:
        context.close()
    }

    void "a provider that an annotation names resolves an injection point"() {
        given:
        ApplicationContext context = buildContext('''
import type { BeanInjectionProvider, Qualifier } from "java:io.micronaut.context";
import { Factory, Prototype, ResolveWith } from "java:io.micronaut.context.annotation";
import type { Argument } from "java:io.micronaut.core.type";
import { Inject, Named, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

@Singleton
export class ExactProvider implements BeanInjectionProvider {
    get(context: any, argument: Argument<any>, qualifier: Qualifier<any> | null, nullable: boolean): any {
        if (context.getPath().peek() === null) {
            throw new Error("No requesting path");
        }
        return nullable ? context.findBean(argument, qualifier).orElse(null) : context.getBean(argument, qualifier);
    }
}

export const Exact = annotation(ResolveWith(ExactProvider));

@Factory
export class Producers {
    @Singleton @Named("exact") list(): string[] { return ["list"]; }
    @Singleton @Named("exact") map(): Map<string, string> { return new Map([["key", "map"]]); }
    @Singleton @Named("exact") element(): string { return "element"; }
}

@Singleton
export class Consumer {
    @Inject @ResolveWith(ExactProvider) @Named("exact") fieldList!: string[];
    @Inject @Exact @Named("exact") metaList!: string[];
    @Inject @ResolveWith(ExactProvider) @Named("exact") fieldMap!: Map<string, string>;
    @Inject ordinaryList!: string[];
    private methodList: string[] = [];

    constructor(@ResolveWith(ExactProvider) @Named("exact") private readonly constructorList: string[]) {
    }

    @Inject
    init(@ResolveWith(ExactProvider) @Named("exact") list: string[]): void {
        this.methodList = list;
    }

    read(): string {
        return `${this.constructorList[0]} ${this.methodList[0]}`;
    }
}

@Singleton
export class NothingProvider implements BeanInjectionProvider {
    get(context: any, argument: Argument<any>, qualifier: Qualifier<any> | null, nullable: boolean): any {
        return null;
    }
}

@Singleton
export class WrongProvider implements BeanInjectionProvider {
    get(context: any, argument: Argument<any>, qualifier: Qualifier<any> | null, nullable: boolean): any {
        return "wrong";
    }
}

export class MissingProvider implements BeanInjectionProvider {
    get(context: any, argument: Argument<any>, qualifier: Qualifier<any> | null, nullable: boolean): any {
        return null;
    }
}

@Prototype
export class Absent {
    @Inject @ResolveWith(NothingProvider) absent: string | null = "not injected";
}

@Prototype
export class Nothing {
    @Inject @ResolveWith(NothingProvider) values!: string[];
}

@Prototype
export class Wrong {
    @Inject @ResolveWith(WrongProvider) values!: string[];
}

@Prototype
export class Missing {
    @Inject @ResolveWith(MissingProvider) values!: string[];
}
''')
        def bean = getBean(context, "app.Consumer")
        def failure = { String name ->
            try {
                getBean(context, "app." + name)
                return ""
            } catch (DependencyInjectionException e) {
                return e.message
            }
        }

        expect:
        bean.fieldList == ["list"]
        bean.metaList == ["list"]
        bean.fieldMap == [key: "map"]
        bean.read() == "list list"
        bean.ordinaryList as Set == ["list", "element"] as Set

        and: "nothing where it may be null, and a failure that names the injection point"
        getBean(context, "app.Absent").absent == null
        failure("Nothing").contains("returned null") && failure("Nothing").contains("values")
        failure("Wrong").contains("returned java.lang.String") && failure("Wrong").contains("values")
        failure("Missing").contains("MissingProvider") && failure("Missing").contains("values")

        cleanup:
        context.close()
    }

    void "what a provider creates for an injection point belongs to the bean that asked for it"() {
        given:
        ApplicationContext context = buildContext('''
import type { BeanInjectionProvider, Qualifier } from "java:io.micronaut.context";
import { Prototype, ResolveWith } from "java:io.micronaut.context.annotation";
import type { Argument } from "java:io.micronaut.core.type";
import { PreDestroy } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Prototype
export class Value {
    @Inject private recorder!: Recorder;

    use(): string {
        return "used";
    }

    @PreDestroy
    close(): void {
        this.recorder.record("value");
    }
}

@Prototype
export class OwnedProvider implements BeanInjectionProvider {
    @Inject private recorder!: Recorder;

    get(context: any, argument: Argument<any>, qualifier: Qualifier<any> | null, nullable: boolean): any {
        return context.getBean(argument, qualifier);
    }

    @PreDestroy
    close(): void {
        this.recorder.record("provider");
    }
}

@Prototype
export class Consumer {
    @Inject @ResolveWith(OwnedProvider) value!: Value;

    use(): string {
        return this.value.use();
    }
}
''')
        def recorder = new io.micronaut.typescript.annotation.processing.test.fixture.Recorder()
        context.registerSingleton(recorder)
        def registration = context.getBeanRegistration(context.classLoader.loadClass("app.Consumer"), null)

        expect:
        registration.bean.use() == "used"
        recorder.recorded() == []

        when:
        registration.close()

        then:
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") } as Set == ["value", "provider"] as Set

        cleanup:
        context.close()
    }
}
