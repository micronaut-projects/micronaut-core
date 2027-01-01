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
import io.micronaut.context.annotation.Executable
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.BeanIntrospectionReference
import io.micronaut.core.beans.BeanMethod
import io.micronaut.core.beans.BeanProperty
import io.micronaut.core.convert.TypeConverter
import io.micronaut.core.reflect.exception.InstantiationException
import io.micronaut.core.type.Argument
import io.micronaut.core.type.GenericPlaceholder
import io.micronaut.inject.ExecutableMethod
import io.micronaut.inject.annotation.EvaluatedAnnotationMetadata
import jakarta.validation.constraints.Size
import spock.lang.PendingFeature

import static io.micronaut.core.beans.BeanIntrospection.FORCE_NULL

/**
 * The introspections of TypeScript data classes, enums and shapes: the counterpart of the Java and Python
 * {@code BeanIntrospectionSpec}, {@code BeanIntrospectionGenericsSpec} and {@code IntrospectionIndexLookupSpec}. The
 * constructors, the members and the type hierarchy of an introspection are in {@code BeanIntrospectionDetailsSpec}.
 */
class BeanIntrospectionSpec extends AbstractTypeScriptTypeElementSpec {

    void "the properties of a data class are read, written and converted"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Size } from "java:jakarta.validation.constraints";
import type { TypeConverter } from "java:io.micronaut.core.convert";
import type { bytes, int, long } from "micronaut";

@Introspected
export class ParentBean {
    listOfBytes: bytes[] | null = null;
}

@Introspected
export class Test extends ParentBean {
    readonly readOnly = "fixed";
    name: string | null = null;
    @Size({ max: 100 })
    age: int = 0;
    total: long = 0;
    ratio = 0.5;
    list: number[] = [];
    stringArray: string[] | null = null;
    raw: bytes | null = null;
    flag = false;
    converter: TypeConverter<string, string[]> | null = null;
}
''')
        BeanIntrospectionReference reference = (BeanIntrospectionReference) classLoader.loadClass('app.$Test$Introspection').newInstance()

        expect: "the reference"
        reference.annotationMetadata.hasAnnotation(Introspected)
        reference.isPresent()
        reference.beanType.name == "app.Test"

        when:
        BeanIntrospection introspection = reference.load()
        def instance = introspection.instantiate()
        BeanProperty name = introspection.getProperty("name", String).get()
        BeanProperty age = introspection.getProperty("age", Integer).get()
        BeanProperty flag = introspection.getProperty("flag", Boolean).get()

        then:
        introspection.hasAnnotation(Introspected)
        instance.getClass().name == "app.Test"
        introspection.propertyNames as List == ["listOfBytes", "readOnly", "name", "age", "total", "ratio", "list", "stringArray", "raw", "flag", "converter"]
        introspection.getProperty("name").isPresent()
        introspection.getProperty("name", String).isPresent()
        !introspection.getProperty("name", Integer).isPresent()
        introspection.getProperty("readOnly", String).get().isReadOnly()
        !name.isReadOnly()
        !name.isWriteOnly()
        name.isReadWrite()
        !flag.get(instance)
        name.get(instance) == null
        age.get(instance) == 0
        age.hasAnnotation(Size)
        introspection.beanProperties.collectEntries { [it.name, it.type] }.subMap("age", "total", "ratio", "list", "stringArray", "raw", "flag") ==
            [age: int, total: long, ratio: double, list: List, stringArray: List, raw: byte[], flag: boolean]
        introspection.getProperty("listOfBytes").get().asArgument().firstTypeVariable.get().type == byte[]
        introspection.getProperty("list").get().asArgument().firstTypeVariable.get().type == Double

        and: "the type arguments of a Java type"
        def converter = introspection.getProperty("converter").get()
        converter.type == TypeConverter
        converter.asArgument().typeParameters*.type == [String, List]
        converter.asArgument().typeParameters[1].typeParameters*.type == [String]

        when:
        flag.set(instance, true)
        name.set(instance, "foo")
        age.set(instance, 10)
        introspection.getProperty("raw", byte[]).get().set(instance, [10] as byte[])
        introspection.getProperty("stringArray", List).get().set(instance, ["foo"])

        then:
        flag.get(instance)
        name.get(instance) == "foo"
        age.get(instance) == 10
        introspection.getProperty("raw", byte[]).get().get(instance) == [10] as byte[]
        introspection.getProperty("stringArray", List).get().get(instance) == ["foo"]

        when:
        age.convertAndSet(instance, "20")
        name.set(instance, "100")

        then:
        age.get(instance) == 20
        name.get(instance, Integer, null) == 100

        when:
        introspection.instantiate("blah")

        then:
        def e = thrown(InstantiationException)
        e.message == "Argument count [1] doesn't match required argument count: 0"
    }

    void "a property is replaced through the constructor where it cannot be set, and through a with method where there is one"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Started {
}

@Introspected
export class CopyMe {
    url: string | null = null;

    constructor(readonly name: string, readonly another: string) {
    }

    withAnother(a: string): CopyMe {
        return this.another === a ? this : new CopyMe(this.name, a.toUpperCase());
    }
}

@Introspected
export class Fixed {
    readonly name = "test";
}
''')
        eventLoops(context)
        BeanIntrospection introspection = getIntrospection(context, "app.CopyMe")
        def copyMe = introspection.instantiate("Test", "Another")
        copyMe.url = "http://test.com"
        BeanProperty property = introspection.getRequiredProperty("name", String)
        BeanProperty another = introspection.getRequiredProperty("another", String)

        when:
        def changed = property.withValue(copyMe, "Changed")

        then:
        property.hasSetterOrConstructorArgument()
        !changed.is(copyMe)
        changed.name == "Changed"
        changed.url == "http://test.com"
        changed.another == "Another"

        and: "the object stays the object where nothing changes"
        property.withValue(changed, "Changed").is(changed)

        when:
        def result = another.withValue(changed, "changed")

        then: "the with method ran"
        !result.is(changed)
        result.another == "CHANGED"

        when:
        BeanIntrospection fixed = getIntrospection(context, "app.Fixed")
        fixed.getRequiredProperty("name", String).withValue(fixed.instantiate(), "try change")

        then:
        def e = thrown(UnsupportedOperationException)
        e.message == "Cannot mutate property [name] that is not mutable via a setter method, field or constructor argument for type: app.Fixed"

        cleanup:
        context.close()
    }

    void "the arguments of the constructor and of a method are found by name"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Person", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class Person {
    p0 = ""; p1 = ""; p2 = ""; p3 = ""; p4 = ""; p5 = ""; p6 = ""; p7 = ""; p8 = ""; p9 = ""; p10 = ""; p11 = "";
    readonly alpha: string;
    readonly beta: string;

    constructor(beta: string, alpha: string, readonly age: int) {
        this.alpha = alpha;
        this.beta = beta;
    }

    @Executable
    greet(greeting: string, suffix: string): string {
        return greeting + this.alpha + suffix;
    }
}
''')
        BeanMethod greet = introspection.beanMethods.find { it.name == "greet" }
        List<String> properties = introspection.beanProperties*.name

        expect: "in the order of the constructor, not of the properties"
        introspection.constructorArguments*.name == ["beta", "alpha", "age"]
        introspection.constructorArgumentIndexOf("beta") == 0
        introspection.constructorArgumentIndexOf("alpha") == 1
        introspection.constructorArgumentIndexOf("missing") == -1
        introspection.getConstructorArgument("beta").get().is(introspection.constructorArguments[0])
        introspection.getConstructorArgument("age").get().type == int
        !introspection.getConstructorArgument("missing").isPresent()
        properties.indexOf("alpha") < properties.indexOf("beta")
        properties.size() == 15
        properties.every { introspection.propertyIndexOf(it) == properties.indexOf(it) }
        introspection.propertyIndexOf("p12") == -1

        and:
        greet.argumentIndexOf("greeting") == 0
        greet.argumentIndexOf("suffix") == 1
        greet.argumentIndexOf("missing") == -1
        greet.getArgument("greeting").get().is(greet.arguments[0])
        !greet.getArgument("missing").isPresent()

        when:
        introspection.constructorArgumentIndexOf(null)

        then:
        thrown(NullPointerException)

        when:
        introspection.propertyIndexOf(null)

        then:
        thrown(NullPointerException)
    }

    void "a property of a type variable is a placeholder, also inside a list"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class Animal {
    name = "";
}

@Introspected
export class Cat extends Animal {
    constructor(readonly lives: int) {
        super();
    }
}

@Introspected
export class Holder<A extends Animal> {
    changing: A | null = null;

    constructor(readonly animal: A, readonly animals: A[], readonly plain: Animal, readonly plains: Animal[]) {
    }

    @Executable
    all(): A[] {
        return this.animals;
    }
}

@Introspected
export class CatHolder extends Holder<Cat> {
}

@Introspected
export class Recursive<T extends Recursive<T>> {
    child: T | null = null;
}

@Introspected
export class Self extends Recursive<Self> {
}

@Introspected
export class Valued<T> {
    value: T | null = null;
}

@Introspected
export class Counted extends Valued<int> {
    override value: int = 1;
}
''')
        Closure<BeanIntrospection> introspection = { String name -> (BeanIntrospection) classLoader.loadClass("app.\$$name\$Introspection").newInstance() }
        BeanIntrospection holder = introspection("Holder")
        Class<?> animalType = classLoader.loadClass("app.Animal")

        expect:
        Argument animal = holder.getProperty("animal").get().asArgument()
        animal instanceof GenericPlaceholder
        animal.isTypeVariable()
        animal.variableName == "A"
        animal.name == "animal"
        animal.type == animalType
        Argument animals = holder.getProperty("animals").get().asArgument()
        animals.type == List
        animals.typeParameters[0] instanceof GenericPlaceholder
        animals.typeParameters[0].isTypeVariable()
        animals.typeParameters[0].variableName == "A"
        animals.typeParameters[0].name == "E"
        animals.typeParameters[0].type == animalType
        !holder.getProperty("plain").get().asArgument().isTypeVariable()
        !holder.getProperty("plains").get().asArgument().typeParameters[0].isTypeVariable()
        holder.getProperty("changing").get().type == animalType
        holder.beanMethods.first().returnType.typeParameters[0].type == animalType

        and: "a class that binds the variable has properties of the type it names, read and written where the variable is declared"
        BeanIntrospection cats = introspection("CatHolder")
        Class<?> catType = classLoader.loadClass("app.Cat")
        cats.getProperty("animal").get().type == catType
        cats.getProperty("animals").get().asArgument().typeParameters[0].type == catType
        def cat = introspection("Cat").instantiate(9)
        def bean = cats.instantiate(cat, [cat], cat, [])
        cats.getProperty("animal").get().get(bean).lives == 9
        cats.getProperty("changing").get().set(bean, cat)
        cats.getProperty("changing").get().get(bean).is(cat)

        and: "a variable bounded by a type that names it"
        introspection("Recursive").getProperty("child").get().type.name == "app.Recursive"
        introspection("Self").getProperty("child").get().type.name == "app.Self"

        and: "a primitive that a class declares for a variable is an object, as it is where the variable is declared"
        introspection("Counted").getProperty("value").get().type == Integer
        introspection("Counted").getProperty("value").get().get(introspection("Counted").instantiate()) == 1
    }

    void "the arguments of the constructor have their type arguments"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Test", '''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Action {
}

@Introspected
export class Test {
    constructor(readonly properties: Map<string, string>, readonly actions: Map<string, Action[]>, readonly flag: boolean | null, readonly deep: string[][][]) {
    }
}
''')

        expect:
        introspection.constructorArguments[0].getTypeVariable("K").get().type == String
        introspection.constructorArguments[0].getTypeVariable("V").get().type == String
        introspection.constructorArguments[1].typeParameters*.typeName == ["java.lang.String", "java.util.List<app.Action>"]
        introspection.constructorArguments[1].typeParameters[1].typeParameters*.typeName == ["app.Action"]
        introspection.constructorArguments[2].type == Boolean
        introspection.constructorArguments[2].isNullable()
        introspection.constructorArguments[3].typeName == "java.util.List<java.util.List<java.util.List<java.lang.String>>>"

        when:
        def bean = introspection.instantiate([a: "b"], [:], null, [[["x"]]])

        then:
        bean.properties == [a: "b"]
        bean.flag == null
        bean.deep == [[["x"]]]
    }

    void "bytes are given to the constructor and handed to the class it extends"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "FormulaDto", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import type { bytes } from "micronaut";

@Introspected
export class FormulaCreationDto {
    constructor(readonly bytes: bytes) {
    }
}

@Introspected
export class FormulaDto extends FormulaCreationDto {
    constructor(readonly otherColumns: string[], bytes: bytes) {
        super(bytes);
    }
}
''')

        expect:
        introspection.instantiate(true, [], [123] as byte[]).bytes == [123] as byte[]
    }

    void "an executable method of a class or of one it extends is a method of the introspection"() {
        given:
        java('''
package methods;

public interface MyInterface {
    default boolean ok() {
        return true;
    }
}
''')
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { MyInterface } from "java:methods";
import type { int } from "micronaut";

@Singleton
export class Started {
}

@Introspected
export abstract class SuperClass {
    updated = "";

    @Executable
    superMethod(): string {
        this.updated = "now";
        return "super";
    }
}

@Introspected
export class MethodTest extends SuperClass implements MyInterface.Required {
    foo = "";

    @Executable
    invokeMe(str: string): string {
        return str;
    }

    @Executable
    invokePrim(i: int): int {
        return i;
    }

    other(): void {
    }
}
''')
        eventLoops(context)
        BeanIntrospection introspection = getIntrospection(context, "app.MethodTest")
        def bean = introspection.instantiate()
        Map<String, BeanMethod> methods = introspection.beanMethods.collectEntries { [it.name, it] }

        expect:
        methods.keySet() == ["invokeMe", "invokePrim", "superMethod"] as Set
        methods.values().every { it.annotationMetadata.hasAnnotation(Executable) }
        methods.values().every { it.declaringBean == introspection }
        methods.invokeMe instanceof ExecutableMethod
        methods.invokeMe.invoke(bean, "test") == "test"
        methods.invokePrim.invoke(bean, 10) == 10
        methods.superMethod.invoke(bean) == "super"
        bean.updated == "now"

        cleanup:
        context.close()
    }

    void "an expression in an annotation of a property is evaluated"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Test", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";

export const Ann = annotation<{ value: string }>();

@Introspected
export class Test {
    @Ann("#{'test'}")
    foo: string | null = null;
}
''')
        def property = introspection.getRequiredProperty("foo", String)

        expect:
        property.annotationMetadata instanceof EvaluatedAnnotationMetadata
        property.stringValue("app.Ann").get() == "test"
    }

    private static final String PERSON = '''
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class Person {
    constructor(readonly name: string, readonly nickname: string | null = "nick", readonly port: int = 8080) {
    }
}
'''

    void "an argument that is left out takes the default where it cannot be null, and an explicit null is null where it can"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Person", PERSON)

        when:
        def omitted = introspection.instantiate(true, ["Fred", null, null] as Object[])
        def explicitNull = introspection.instantiate(true, ["Fred", FORCE_NULL, 9090] as Object[])
        def built = introspection.builder().with("name", "Fred").with("nickname", "Freddy").with("nickname", FORCE_NULL).build()

        then:
        omitted.name == "Fred"
        omitted.port == 8080
        explicitNull.nickname == null
        explicitNull.port == 9090
        built.nickname == null
        built.port == 8080

        when: "an explicit null for what cannot be null"
        introspection.instantiate(true, [FORCE_NULL, null, null] as Object[])

        then:
        thrown(InstantiationException)
    }

    @PendingFeature(reason = "The Java type of the class reads a null as a null for a property that can be null, and is not told that the argument was left out")
    void "an argument that is left out takes the default of a property that can be null"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Person", PERSON)

        expect:
        introspection.instantiate(true, ["Fred", null, null] as Object[]).nickname == "nick"
    }
}
