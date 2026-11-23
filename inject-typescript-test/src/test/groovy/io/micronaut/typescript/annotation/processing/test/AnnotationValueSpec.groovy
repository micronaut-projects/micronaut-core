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

import io.micronaut.context.annotation.ConfigurationReader
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.TypeHint
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Error
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.ArrayAliases
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Arrays
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Defaults
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Fruit
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.FruitAnn
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Instantiated
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.MultipleAlias
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Nested
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Singles
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.TopLevel
import io.micronaut.typescript.compiler.TypeScriptCompilationException
import jakarta.validation.Constraint
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotNull
import spock.lang.PendingFeature

import static io.micronaut.core.annotation.AnnotationMetadata.VALUE_MEMBER

/**
 * The values of the members of decorators: of every kind, as they are written in the source, as the bean definition
 * has them, and where they are left out.
 */
class AnnotationValueSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String FIXTURES = 'java:io.micronaut.typescript.annotation.processing.test.fixture.annotations'

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    void "arrays of every kind"() {
        given:
        AnnotationValue<?> value = annotationOfTest(Arrays.name, '''
@Arrays({
    booleans: [true, false], bytes: [1, -2], chars: ["a", "b"], doubles: [1.1, 2], floats: [1.5, -2.5], ints: [10, 20],
    longs: [30, 9007199254740991], shorts: [5, 10], strings: ["one", "two"], classes: [UUID, Locale, Part],
    fruits: [Fruit.PEAR, Fruit.PLUM], annotations: [Nested({ num: 1 }), Nested("two")]
})
''')

        expect:
        value.booleanValues("booleans") == [true, false] as boolean[]
        value.byteValues("bytes") == [1, -2] as byte[]
        value.charValues("chars") == ['a', 'b'] as char[]
        value.doubleValues("doubles") == [1.1d, 2d] as double[]
        value.floatValues("floats") == [1.5f, -2.5f] as float[]
        value.intValues("ints") == [10, 20] as int[]
        value.longValues("longs") == [30, 9007199254740991] as long[]
        value.shortValues("shorts") == [5, 10] as short[]
        value.stringValues("strings") == ["one", "two"] as String[]
        value.annotationClassValues("classes")*.name == ["java.util.UUID", "java.util.Locale", "app.Part"]
        value.enumValues("fruits", Fruit) == [Fruit.PEAR, Fruit.PLUM] as Fruit[]
        value.getAnnotations("annotations", Nested)*.values == [[num: 1], [value: "two"]]

        and: "with their own type, not only where it is asked for"
        value.values["doubles"] == [1.1d, 2d] as double[]
        value.values["floats"] == [1.5f, -2.5f] as float[]
        value.values["longs"] == [30, 9007199254740991] as long[]
        value.values["bytes"] == [1, -2] as byte[]
    }

    void "an array of one item is written without brackets"() {
        given:
        AnnotationValue<?> value = annotationOfTest(Arrays.name, '''
@Arrays({ booleans: true, bytes: 1, chars: "a", doubles: 2, floats: 1.5, ints: 10, longs: 30, shorts: 5, strings: "one", classes: UUID,
    fruits: Fruit.PEAR, annotations: Nested })
''')

        expect:
        value.booleanValues("booleans") == [true] as boolean[]
        value.byteValues("bytes") == [1] as byte[]
        value.charValues("chars") == ['a'] as char[]
        value.doubleValues("doubles") == [2d] as double[]
        value.floatValues("floats") == [1.5f] as float[]
        value.intValues("ints") == [10] as int[]
        value.longValues("longs") == [30] as long[]
        value.shortValues("shorts") == [5] as short[]
        value.stringValues("strings") == ["one"] as String[]
        value.annotationClassValues("classes")*.name == ["java.util.UUID"]
        value.enumValues("fruits", Fruit) == [Fruit.PEAR] as Fruit[]
        value.getAnnotations("annotations", Nested)*.values == [[:]]
    }

    void "an empty array is the value of a member"() {
        given:
        AnnotationValue<?> value = annotationOfTest(Arrays.name, '''
@Arrays({ booleans: [], bytes: [], chars: [], doubles: [], floats: [], ints: [], longs: [], shorts: [], strings: [], classes: [], fruits: [], annotations: [] })
''')

        expect:
        value.values.keySet()*.toString() as Set == Arrays.declaredMethods*.name as Set
        value.values.values().every { it.length == 0 }
        value.values["ints"] instanceof int[]
        value.values["longs"] instanceof long[]
        value.values["strings"] instanceof String[]
        value.values["classes"] instanceof AnnotationClassValue[]
        value.values["annotations"] instanceof AnnotationValue[]
    }

    void "a value of every kind is of the type the member declares"() {
        given:
        AnnotationValue<?> value = annotationOfTest(Singles.name, '''
@Singles({ aBoolean: true, aByte: -1, aChar: "x", aDouble: 2, aFloat: 1.5, anInt: 3, aLong: 4, aShort: 5, aString: "six", aClass: Part, fruit: Fruit.PLUM })
''')

        expect:
        value.values["aBoolean"] == true
        value.values["aByte"].equals((byte) -1)
        value.values["aChar"].equals((char) 'x')
        value.values["aDouble"].equals(2d)
        value.values["aFloat"].equals(1.5f)
        value.values["anInt"].equals(3)
        value.values["aLong"].equals(4L)
        value.values["aShort"].equals((short) 5)
        value.values["aString"] == "six"
        value.annotationClassValue("aClass").get().name == "app.Part"
        value.enumValue("fruit", Fruit).get() == Fruit.PLUM
    }

    void "a value that does not fit the member fails the build: #members"() {
        when:
        List<String> errors = buildErrors("app", source("@Singles({ $members })"))

        then:
        errors.every { it.startsWith("src/app/source.ts(10,") }
        errors.any { it.contains("TS2769") }

        where:
        members << ['aByte: "one"', 'aBoolean: 1', 'aString: 2', 'fruit: "PEAR"', 'aClass: "app.Part"', 'anInt: [1]']
    }

    void "a constant of the source is its value in a decorator: #constant"() {
        given:
        AnnotationMetadata metadata = metadataOfTest("""
const WRITTEN = "blah";
const ARRAY = [WRITTEN, "other"] as const;
class Constants {
    static readonly NAME = "named";
    static readonly COUNT = 7;
}

@Requires({ property: $constant })
""")

        expect:
        metadata.stringValue(Requires, "property").get() == value

        where:
        constant                               | value
        "WRITTEN"                              | "blah"
        "Constants.NAME"                       | "named"
        "`templated`"                          | "templated"
        "MetadataOfJava.VALUE_MEMBER"          | "value"
    }

    void "a constant that is a number is of the type the member declares"() {
        given:
        AnnotationValue<?> value = annotationOfTest(Singles.name, '''
const COUNT = 7;
class Constants {
    static readonly RATIO = 0.5;
    static readonly FLAG = true;
}

@Singles({ aLong: COUNT, aByte: COUNT, aFloat: Constants.RATIO, aDouble: COUNT, aBoolean: Constants.FLAG })
''')

        expect:
        value.values["aLong"].equals(7L)
        value.values["aByte"].equals((byte) 7)
        value.values["aFloat"].equals(0.5f)
        value.values["aDouble"].equals(7d)
        value.values["aBoolean"] == true
    }

    void "an annotation is the value of a member"() {
        given:
        AnnotationMetadata metadata = metadataOfTest("@TopLevel({ nested: Nested({ num: 11 }) })")

        expect:
        metadata.hasAnnotation(TopLevel)
        metadata.getValue(TopLevel, "nested").isPresent()
        metadata.getValue(TopLevel, "nested", Nested).get().num() == 11
        metadata.synthesize(TopLevel).nested().num() == 11
        metadata.synthesize(TopLevel).nested().value() == ""

        when: "it is left out, and is the default of the member"
        metadata = metadataOfTest("@TopLevel")
        AnnotationValue<?> nested = (AnnotationValue<?>) metadata.getAnnotation(TopLevel).defaultValues["nested"]

        then:
        nested.annotationName == Nested.name
        nested.defaultValues["num"] == 10
    }

    void "a constant of an enum is the value of a member"() {
        given:
        AnnotationMetadata metadata = metadataOfTest('''
@Requires({ sdk: Requires.Sdk.JAVA, version: "1.8" })
@FruitAnn(Fruit.PEAR)
''')

        expect:
        metadata.enumValue(Requires, "sdk", Requires.Sdk).get() == Requires.Sdk.JAVA
        metadata.getValue(Requires, "sdk", Requires.Sdk).get() == Requires.Sdk.JAVA
        metadata.getValue(Requires, "version").get() == "1.8"

        and: "whatever the constant says it is"
        metadata.synthesize(FruitAnn).value() == Fruit.PEAR
        metadata.enumValue(FruitAnn, Fruit).get() == Fruit.PEAR
        metadata.enumValue(FruitAnn, "value", Fruit).get() == Fruit.PEAR
        metadata.enumValue(FruitAnn.name, Fruit).get() == Fruit.PEAR
        metadata.enumValue(FruitAnn.name, "value", Fruit).get() == Fruit.PEAR

        when:
        def method = buildBeanDefinition("app", "Test", '''
import { HttpStatus } from "java:io.micronaut.http";
import { Error } from "java:io.micronaut.http.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
    @Error({ status: HttpStatus.NOT_FOUND })
    notFound(): void {
    }
}
''').getRequiredMethod("notFound")

        then:
        method.stringValue(Error, "status").get() == "NOT_FOUND"
        method.enumValue(Error, "status", HttpStatus).get() == HttpStatus.NOT_FOUND
    }

    void "a member that is an object of the class it names"() {
        expect:
        metadataOfTest("@Instantiated(Instantiated.ToInstantiate)").getValue(Instantiated, Instantiated.ToInstantiate).get() instanceof Instantiated.ToInstantiate
    }

    void "an annotation another type declares"() {
        given:
        AnnotationMetadata metadata = metadataOfTest('@Defaults.Named("inner")')

        expect:
        metadata.hasAnnotation(Defaults.Named)
        metadata.hasDeclaredAnnotation(Defaults.Named)
        metadata.stringValue(Defaults.Named).get() == "inner"
    }

    void "names of classes in an array"() {
        given:
        AnnotationMetadata metadata = metadataOfTest('@TypeHint({ value: UUID, typeNames: ["[Ljava.util.UUID;", "java.util.UUID"] })')

        expect:
        metadata.classValues(TypeHint) == [UUID] as Class[]
        metadata.stringValues(TypeHint) == ["java.util.UUID"] as String[]
        metadata.getValue(TypeHint, String[]).get() == ["java.util.UUID"] as String[]
        metadata.stringValues(TypeHint, "typeNames") == ["[Ljava.util.UUID;", "java.util.UUID"] as String[]
    }

    void "another name for an array, also an empty one, or for an annotation"() {
        given:
        Map<CharSequence, Object> values = metadataOfTest('''
@ArrayAliases({
    intArray1Alias: [], intArray2Alias: [1, 2, 3], stringArray1Alias: [], stringArray2Alias: "", stringArray3Alias: "A",
    fruitArray1Alias: [], fruitArray2Alias: Fruit.PLUM, fruitArray3Alias: [Fruit.APPLE, Fruit.PEAR], classesArray1Alias: [], classesArray2Alias: [UUID],
    annAlias: Defaults.Named("foo"), annotationsArray1Alias: [], annotationsArray2Alias: [Defaults.Named("foo"), Defaults.Named("bar")]
})
''').getValues(ArrayAliases.name)

        expect:
        values["intArray1"] == new int[0]
        values["intArray2"] == [1, 2, 3] as int[]
        values["stringArray1"] == new String[0]
        values["stringArray2"] == [""] as String[]
        values["stringArray3"] == ["A"] as String[]
        values["fruitArray1"] == new String[0]
        values["fruitArray2"] == ["PLUM"] as String[]
        values["fruitArray3"] == ["APPLE", "PEAR"] as String[]
        values["classesArray1"] == new AnnotationClassValue[0]
        values["classesArray2"] == [new AnnotationClassValue(UUID)] as AnnotationClassValue[]
        values["ann"] == named("foo")
        values["annotationsArray1"] == new AnnotationValue[0]
        values["annotationsArray2"] == [named("foo"), named("bar")] as AnnotationValue[]
    }

    void "members that are another name for each other, and for a member of another annotation"() {
        given:
        AnnotationMetadata metadata = metadataOfTest('@MultipleAlias("test")')

        expect:
        metadata.hasDeclaredStereotype(ConfigurationReader)
        // a visitor of Micronaut makes the value of a configuration reader its prefix
        metadata.stringValue(ConfigurationReader, "prefix").get() == "test"
        metadata.hasDeclaredAnnotation(MultipleAlias)
        metadata.stringValue(MultipleAlias).get() == "test"
        metadata.stringValue(MultipleAlias, "id").get() == "test"
    }

    void "members of an annotation of TypeScript that are another name for each other, and for a member of another annotation"() {
        given:
        String declared = '''
import { AliasFor, Executable } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

@Bindable
class ShoppingCartMembers {
    @AliasFor({ annotation: Bindable, member: "value" })
    value?: string;
}
export const ShoppingCart = annotation(ShoppingCartMembers);

class NameAuthorizationMembers {
    @AliasFor({ member: "name" })
    value?: string;

    @AliasFor({ member: "value" })
    name?: string;
}
export const NameAuthorization = annotation(NameAuthorizationMembers);

@Singleton
export class Test {
    @Executable
    @NameAuthorization({ name: "Bob" })
    show(@ShoppingCart("cartId") sessionId: int): int {
        return sessionId;
    }
}
'''
        def definition = buildBeanDefinition("app", "Test", declared)
        Class<?> cart = definition.class.classLoader.loadClass("app.ShoppingCart")
        def method = definition.executableMethods.first()

        expect:
        cart.isAnnotation()
        method.arguments[0].annotationMetadata.getAnnotationTypeByStereotype(Bindable).get() == cart
        method.arguments[0].annotationMetadata.stringValue(cart).get() == "cartId"
        method.arguments[0].annotationMetadata.stringValue(Bindable).get() == "cartId"

        and:
        method.stringValue("app.NameAuthorization").get() == "Bob"
        method.stringValue("app.NameAuthorization", "name").get() == "Bob"
    }

    void "an annotation of TypeScript takes another one, a member of an enum and a class"() {
        given:
        def definition = buildBeanDefinition("app", "Test", '''
import { Bean } from "java:io.micronaut.context.annotation";
import { Repeatable } from "java:java.lang.annotation";
import { annotation } from "micronaut";
import type { int, JavaClassLiteral } from "micronaut";

export enum Size {
    Small = "small",
    ExtraLarge = "xl"
}

class AuditsMembers {
    declare value: (typeof Audit)[];
}
export const Audits = annotation(AuditsMembers);

@Repeatable(Audits)
class AuditMembers {
    declare value: string;
}
export const Audit = annotation(AuditMembers);

export const Cylinders = annotation<{ value: int; size: Size }>();
class EngineMembers {
    declare cylinders: typeof Cylinders;
    declare sizes: Size[];
    declare type: JavaClassLiteral;
    declare types: JavaClassLiteral[];
    audit?: typeof Audit = Audit("none");
}
export const Engine = annotation(EngineMembers);

@Bean
@Audits([Audit("created"), Audit("paid")])
@Engine({ cylinders: Cylinders({ value: 8, size: Size.ExtraLarge }), sizes: [Size.Small, Size.ExtraLarge], type: Test, types: [Test, String] })
export class Test {
}
''')
        AnnotationValue<?> engine = definition.getAnnotation("app.Engine")

        expect:
        definition.getAnnotationValuesByName("app.Audit")*.stringValue()*.get() == ["created", "paid"]
        engine.getAnnotation("cylinders").get().values == [value: 8, size: "EXTRA_LARGE"]
        engine.stringValues("sizes") == ["SMALL", "EXTRA_LARGE"] as String[]
        engine.annotationClassValue("type").get().name == "app.Test"
        engine.annotationClassValues("types")*.name == ["app.Test", "java.lang.String"]
        engine.defaultValues["audit"].stringValue().get() == "none"
    }

    void "an annotation of TypeScript takes an annotation of Java"() {
        given:
        def definition = buildBeanDefinition("app", "Test", """
import { Nested } from "$FIXTURES";
import { Bean, Property } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";

class HolderMembers {
    declare nested: typeof Nested;
    declare property: typeof Property;
}
export const Holder = annotation(HolderMembers);

@Bean
@Holder({ nested: Nested({ num: 3 }), property: Property({ name: "two" }) })
export class Test {
}
""")

        expect:
        definition.getAnnotation("app.Holder").getAnnotation("nested").get().values == [num: 3]
        definition.getAnnotation("app.Holder").getAnnotation("property").get().values == [name: "two"]
    }

    @PendingFeature(reason = "Where an annotation of Java that declares types is called, its declaration gives a decorator without those types, which is not of the type of the annotation", exceptions = [TypeScriptCompilationException])
    void "an annotation of TypeScript takes an annotation of Java that declares types of its own"() {
        given:
        def definition = buildBeanDefinition("app", "Test", '''
import { Bean, Requires } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";

class HolderMembers {
    declare requires: (typeof Requires)[];
}
export const Holder = annotation(HolderMembers);

@Bean
@Holder({ requires: [Requires({ property: "one" })] })
export class Test {
}
''')

        expect:
        definition.getAnnotation("app.Holder").getAnnotations("requires")*.values == [[property: "one"]]
    }

    void "the annotations of an annotation of TypeScript have members of every kind"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import { AnnotationExpressionContext, Requires } from "java:io.micronaut.context.annotation";
import { BeanContext } from "java:io.micronaut.context";
import { Constraint } from "java:jakarta.validation";
import { annotation } from "micronaut";
import type { JavaClass } from "micronaut";

export class AnnotationContext {
}

export class AnnotationMemberContext {
}

@Requires({ beans: BeanContext, classes: AnnotationContext })
@InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT })
@AnnotationExpressionContext(AnnotationContext)
class CustomMembers {
    @AnnotationExpressionContext(AnnotationMemberContext)
    value?: string;
}
export const Custom = annotation(CustomMembers);

@Constraint({ validatedBy: [] })
class E164Members {
    message?: string = "{example.micronaut.E164.message}";
    groups?: JavaClass[] = [];
    payload?: JavaClass[];
}
export const E164 = annotation(E164Members);
''')
        Class<?> custom = classLoader.loadClass("app.Custom")
        Class<?> e164 = classLoader.loadClass("app.E164")

        expect:
        custom.getAnnotation(Requires).beans()*.name == ["io.micronaut.context.BeanContext"]
        custom.getAnnotation(Requires).classes()*.name == ["app.AnnotationContext"]
        custom.getAnnotation(io.micronaut.aop.InterceptorBinding).kind().name() == "POST_CONSTRUCT"

        and:
        e164.isAnnotation()
        e164.getAnnotation(Constraint).validatedBy().length == 0
        e164.getMethod("message").defaultValue == "{example.micronaut.E164.message}"
        e164.getMethod("groups").returnType == Class[]
        e164.getMethod("groups").defaultValue == [] as Class[]
        e164.getMethod("payload").returnType == Class[]
        e164.getMethod("payload").defaultValue == [] as Class[]
    }
    void "a constraint and the container of a constraint"() {
        given:
        def definition = buildBeanDefinition("app", "Test", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Digits, NotNull } from "java:jakarta.validation.constraints";

@Singleton
export class Test {
    @NotNull.List([NotNull])
    @Executable
    contained(): string {
        return "";
    }

    @Executable
    digits(@Digits({ integer: 3, fraction: 2 }) amount: string): void {
    }
}
''')
        AnnotationMetadata contained = definition.getRequiredMethod("contained").annotationMetadata
        AnnotationMetadata digits = definition.getRequiredMethod("digits", String).arguments[0].annotationMetadata

        expect: "an annotation is found by its name in a container"
        contained.hasAnnotation(NotNull)
        contained.hasDeclaredAnnotation(NotNull)
        contained.getAnnotationValuesByType(NotNull).size() == 1
        contained.getAnnotationValuesByName(NotNull.name).size() == 1

        and:
        digits.hasDeclaredAnnotation(Digits)
        digits.getAnnotationValuesByType(Digits).collect { [it.intValue("integer").asInt, it.intValue("fraction").asInt] } == [[3, 2]]
        digits.getAnnotationValuesByName(Digits.name).size() == 1
    }

    void "a method whose type variable is bound by itself has its defaults written"() {
        given:
        def definition = buildBeanDefinition("app", "Test", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { JavaClass } from "micronaut";

@Singleton
export class Test {
    @Executable
    someMethod<E extends Comparable<E>>(type: JavaClass<E>): void {
    }
}

export interface Comparable<T> {
    compareTo(other: T): number;
}
''')

        expect:
        definition.executableMethods.first().arguments.length == 1
    }

    void "a decorator that is a function of the application is no annotation"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { Post, Body, Controller } from "java:io.micronaut.http.annotation";
import { Singleton } from "java:jakarta.inject";

export function plain(target: Function): void {
}

export const factory = (value: string) => (target: Function): void => undefined;

@plain
@factory("x")
@Singleton
export class Test {
}

@Controller("/people")
export class People {
    @Post("/hello")
    create(@Body person: string): string {
        return person;
    }
}
''')

        when:
        classLoader.loadClass(name)

        then:
        thrown(ClassNotFoundException)

        where:
        name << ["app.plain", "app.factory", "app.create"]
    }

    private static AnnotationValue<?> named(String value) {
        return AnnotationValue.builder(Defaults.Named).value(value).build()
    }

    private static String source(String decorators) {
        return """
import { ArrayAliases, Arrays, Defaults, Fruit, FruitAnn, Instantiated, MultipleAlias, Nested, Singles, TopLevel } from "$FIXTURES";
import { Bean, Requires } from "java:io.micronaut.context.annotation";
import { AnnotationMetadata as MetadataOfJava, TypeHint } from "java:io.micronaut.core.annotation";
import { Locale, UUID } from "java:java.util";

export class Part {
}

$decorators
@Bean
export class Test {
}
"""
    }

    private AnnotationMetadata metadataOfTest(String decorators) {
        return buildBeanDefinition("app", "Test", source(decorators)).annotationMetadata
    }

    // The annotation as the element has it and as the definition has it, which are the same
    private AnnotationValue<?> annotationOfTest(String annotation, String decorators) {
        AnnotationValue<?> written = metadataOfTest(decorators).getAnnotation(annotation)
        AnnotationValue<?> compiled = buildClassElement("app", source(decorators), "Test") { it.getAnnotation(annotation) }
        assert compiled.values.keySet()*.toString() as Set == written.values.keySet()*.toString() as Set
        assert compiled == written
        return written
    }
}
