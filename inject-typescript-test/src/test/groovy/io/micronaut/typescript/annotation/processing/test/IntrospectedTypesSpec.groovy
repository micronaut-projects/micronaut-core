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
import io.micronaut.core.beans.EnumBeanIntrospection
import io.micronaut.core.reflect.exception.InstantiationException
import jakarta.validation.Constraint
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import spock.lang.PendingFeature

import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * What an introspection of a TypeScript source is asked for beside its properties: the second part of
 * {@code BeanIntrospectionSpec}.
 */
class IntrospectedTypesSpec extends AbstractTypeScriptTypeElementSpec {

    void "properties are indexed by the annotations they carry"() {
        given:
        java('''
package jakarta.persistence;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Entity {
}
''', '''
package jakarta.persistence;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD})
public @interface Id {
}
''')
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Entity, Id } from "java:jakarta.persistence";
import { NotBlank, NotNull } from "java:jakarta.validation.constraints";
import { annotation } from "micronaut";
import type { long } from "micronaut";

export const MappedOne = annotation<{ value?: string }>();
export const MappedTwo = annotation<{ value?: string }>();

@Introspected({ indexed: [
    Introspected.IndexedAnnotation({ annotation: MappedOne, member: "value" }),
    Introspected.IndexedAnnotation({ annotation: MappedTwo, member: "value" })
] })
export class Mapped {
    @MappedOne("test_version")
    version: long | null = null;
    @MappedOne
    @MappedTwo("xyz")
    ln: string | null = null;
    @MappedOne("test_name")
    name: string | null = null;
    other = "";
}

@Introspected
export class Validated {
    @NotNull
    url = "";
    @NotBlank
    name = "";
    plain = "";
}

@Entity
export class Person {
    @Id
    id: long | null = null;
    name = "";
}
''')
        Closure<BeanIntrospection> introspection = { String name -> (BeanIntrospection) classLoader.loadClass("app.\$$name\$Introspection").newInstance() }
        BeanIntrospection mapped = introspection("Mapped")
        Class one = classLoader.loadClass("app.MappedOne")
        Class two = classLoader.loadClass("app.MappedTwo")

        expect:
        mapped.getIndexedProperties(one).size() == 3
        mapped.getIndexedProperty(one, "test_version").get().name == "version"
        mapped.getIndexedProperty(one, "test_name").get().name == "name"
        mapped.getIndexedProperty(one, null).get().name == "ln"
        mapped.getIndexedProperty(one, "unknown").isEmpty()
        mapped.getIndexedProperty(two, "xyz").get().name == "ln"
        mapped.getIndexedProperty(two, null).isEmpty()

        and: "constraints are indexed without being asked for"
        introspection("Validated").getIndexedProperties(Constraint)*.name as Set == ["url", "name"] as Set
        introspection("Validated").getIndexedProperties(Deprecated).empty

        and: "an entity is introspected without being marked so"
        BeanIntrospection person = introspection("Person")
        person.propertyNames as Set == ["id", "name"] as Set
        person.getRequiredProperty("id", Long).hasAnnotation("jakarta.persistence.Id")
        person.instantiate() != null
    }

    void "a static method marked as the creator creates the object, and the constructor is left to the class"() {
        given:
        ApplicationContext context = buildContext('''
import { Creator, Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Started {
}

@Introspected
export class Named {
    constructor(readonly name: string) {
    }

    @Creator
    static forName(name: string): Named {
        return new Named(name + "!");
    }
}

@Introspected
export class Defaulted {
    constructor(readonly name: string) {
    }

    @Creator
    static create(): Defaulted {
        return new Defaulted("default");
    }
}
''')
        eventLoops(context)
        BeanIntrospection named = getIntrospection(context, "app.Named")
        BeanIntrospection defaulted = getIntrospection(context, "app.Defaulted")

        expect:
        named.constructorArguments*.name == ["name"]
        named.getRequiredProperty("name", String).get(named.instantiate("Sally")) == "Sally!"
        defaulted.constructorArguments.length == 0
        defaulted.getRequiredProperty("name", String).get(defaulted.instantiate()) == "default"

        when:
        named.instantiate()

        then:
        thrown(InstantiationException)

        when:
        defaulted.instantiate("Sally")

        then:
        thrown(InstantiationException)

        cleanup:
        context.close()
    }

    void "an abstract data class and a class it is extended by"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export abstract class Test {
    name = "";
    author = "";
    abstract age(): number;
}

@Introspected
export class Concrete extends Test {
    age(): number {
        return 1;
    }
}

export class Plain {
    name = "";
}
''')
        BeanIntrospection introspection = (BeanIntrospection) classLoader.loadClass('app.$Test$Introspection').newInstance()

        expect:
        introspection.beanProperties*.name == ["name", "author"]
        ((BeanIntrospection) classLoader.loadClass('app.$Concrete$Introspection').newInstance()).beanProperties*.name == ["name", "author"]

        when: "a class that does not ask for an introspection has none"
        classLoader.loadClass('app.$Plain$Introspection')

        then:
        thrown(ClassNotFoundException)
    }

    void "an enum a data class names has an introspection that creates a constant by its name"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Size", '''
import { Introspected } from "java:io.micronaut.core.annotation";

export enum Size {
    Small = "small",
    Large = "large"
}

@Introspected
export class Box {
    size = Size.Small;
}
''')

        expect:
        introspection instanceof EnumBeanIntrospection
        introspection.constants*.value*.name() == ["SMALL", "LARGE"]
        introspection.constructorArguments*.name == ["name"]
        introspection.instantiate("SMALL").name() == "SMALL"

        when:
        introspection.instantiate()

        then:
        thrown(InstantiationException)
    }

    void "a TypeScript class asks for the introspections of Java types, by class, by name and by package"() {
        given:
        java('''
package external;

public class Outer {
    private String name;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }
}
''', '''
package external;

import io.micronaut.context.annotation.Executable;

public interface Named {
    String getName();

    @Executable
    default String name() {
        return getName();
    }
}
''', '''
package external;

public abstract class Base {
    private int age;

    public int getAge() {
        return age;
    }
}
''', '''
package external;

import io.micronaut.core.annotation.Introspected;

@Introspected
public class Already {
}
''')
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Already, Base, Named, Outer } from "java:external";

@Introspected({ classes: [Outer, Named, Already] })
export class Imports {
}

@Introspected({ classNames: ["external.Base"], targetPackage: "app.intro" })
export class ByName {
}

@Introspected({ targetPackage: "app.elsewhere" })
export class Elsewhere {
    name = "";
}
''')
        Closure<BeanIntrospection> introspection = { String name -> ((BeanIntrospectionReference) classLoader.loadClass(name).newInstance()).load() }

        expect:
        BeanIntrospection outer = introspection('app.$external_Outer$Introspection')
        outer.beanType.name == "external.Outer"
        outer.getProperty("name").isPresent()
        outer.instantiate() != null
        BeanIntrospection named = introspection('app.$external_Named$Introspection')
        named.beanType.isInterface()
        named.beanProperties*.name == ["name"]
        named.beanMethods*.name == ["name"]
        introspection('app.intro.$external_Base$Introspection').beanProperties*.name == ["age"]
        introspection('app.elsewhere.$Elsewhere$Introspection').propertyNames as List == ["name"]

        when: "the class that asks for them has none of its own"
        classLoader.loadClass('app.$Imports$Introspection')

        then:
        thrown(ClassNotFoundException)
    }

    void "properties are included and excluded by name, and named as Java names them"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import type { Duration, Instant, LocalDate } from "java:java.time";
import type { UUID } from "java:java.util";

@Introspected({ excludes: ["ignored"] })
export class Excluding {
    name = "";
    ignored = "";
}

@Introspected({ includes: ["name"] })
export class Including {
    name = "";
    ignored = "";
}

@Introspected
export class Names {
    xForwardedFor = "";
    URL = "";
    aB = "";
    snake_case = "";
    isOn = true;
}

@Introspected
export class JavaValues {
    uuid: UUID | null = null;
    duration: Duration | null = null;
    instant: Instant | null = null;
    date: LocalDate | null = null;
    at: Date | null = null;
    amount: bigint | null = null;
}
''')
        Closure<BeanIntrospection> introspection = { String name -> (BeanIntrospection) classLoader.loadClass("app.\$$name\$Introspection").newInstance() }
        BeanIntrospection names = introspection("Names")
        def bean = names.instantiate()
        BeanIntrospection values = introspection("JavaValues")
        def holder = values.instantiate()
        Map<String, Object> given = [uuid: UUID.randomUUID(), duration: Duration.ofSeconds(3), instant: Instant.EPOCH, date: LocalDate.EPOCH, at: Instant.EPOCH, amount: 7G]
        given.each { name, value -> values.getProperty(name).get().set(holder, value) }

        expect:
        introspection("Excluding").propertyNames as List == ["name"]
        introspection("Including").propertyNames as List == ["name"]
        names.propertyNames as List == ["xForwardedFor", "URL", "aB", "snake_case", "isOn"]
        names.getRequiredProperty("xForwardedFor", String).set(bean, "x")
        names.getRequiredProperty("xForwardedFor", String).get(bean) == "x"
        names.getRequiredProperty("URL", String).get(bean) == ""
        names.getRequiredProperty("isOn", boolean).get(bean)

        and:
        values.beanProperties.collectEntries { [it.name, it.type] } ==
            [uuid: UUID, duration: Duration, instant: Instant, date: LocalDate, at: Instant, amount: BigInteger]
        values.beanProperties.every { it.isNullable() && it.get(holder) == given[it.name] }
    }

    void "a constraint is written several times, each for a group, and an annotation of a parameter names a class"() {
        given:
        java('''
package using;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface Using {
    Class<?> value();
}
''')
        BeanIntrospection introspection = buildBeanIntrospection("app", "Address", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { NotBlank, Size } from "java:jakarta.validation.constraints";
import { javaInterface } from "micronaut";
import { Using } from "java:using";

export const GroupOne = javaInterface();
export const GroupTwo = javaInterface();
export const GroupThree = javaInterface();

export class Serializer {
}

@Introspected
export class Address {
    @NotBlank({ groups: [GroupOne] })
    @NotBlank({ groups: [GroupThree], message: "different message" })
    @Size({ min: 5, max: 20, groups: [GroupTwo] })
    street = "";

    constructor(@Using(Serializer) readonly city: string) {
    }
}
''')

        expect:
        introspection.getProperty("street").get().getAnnotationValuesByType(NotBlank)*.stringValues("groups")*.toList() == [["app.GroupOne"], ["app.GroupThree"]]
        introspection.getProperty("street").get().getAnnotationValuesByType(Size)[0].stringValues("groups") as List == ["app.GroupTwo"]
        introspection.constructorArguments[0].annotationMetadata.stringValue("using.Using").get() == "app.Serializer"
    }

    void "data that holds itself is refused as it is copied, with what to do about it"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Introspected
export class Contact {
    phones: Phone[] = [];

    constructor(readonly name: string) {
    }
}

@Introspected
export class Phone {
    contact: Contact | null = null;

    constructor(readonly number: string) {
    }
}

@Singleton
export class Book {
    number(contact: Contact): string {
        return contact.phones[0].number;
    }
}
''')
        def book = getBean(context, "app.Book")
        def contact = context.classLoader.loadClass("app.Contact").newInstance("Sergio")
        def phone = context.classLoader.loadClass("app.Phone").newInstance("555-0100")
        contact.phones = [phone]
        phone.contact = contact

        when: "the copy for JavaScript reaches the contact again through its phone"
        book.number(contact)

        then: "it stops there, where it would otherwise copy without end"
        Exception e = thrown()
        List<Throwable> causes = []
        for (Throwable cause = e; cause != null && !causes.contains(cause); cause = cause.cause) {
            causes << cause
        }
        causes.any { it.message?.contains("An object of [app.Contact] holds itself") }
        !causes.any { it instanceof StackOverflowError }

        when: "the reference back is left out"
        phone.contact = null

        then:
        book.number(contact) == "555-0100"

        cleanup:
        context?.close()
    }

    void "a data class cannot extend a Java class, whose state no copy keeps"() {
        given:
        java('''
package bases;

public class Base {
    private String name;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }
}
''')

        expect:
        buildErrors("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Base } from "java:bases";

@Introspected
export class Data extends Base {
    own = "";
}
''').any { it.contains("the class cannot extend the Java class [bases.Base]") }
    }

    @PendingFeature(reason = "The properties of a data class are its fields: a getter it has from a Java interface is none")
    void "a getter that a Java interface writes is a property"() {
        given:
        java('''
package defaults;

public interface Foo {
    default String getBar() {
        return "good";
    }
}
''')
        BeanIntrospection introspection = buildBeanIntrospection("app", "Test", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import type { Foo } from "java:defaults";

@Introspected
export class Test implements Foo.Required {
}
''')

        expect:
        introspection.getRequiredProperty("bar", String).get(introspection.instantiate()) == "good"
    }

    @PendingFeature(reason = "The element of a TypeScript interface with methods has no properties: its getters are methods alone")
    void "the getters of an interface of the sources are the properties of its introspection"() {
        expect:
        ((BeanIntrospection) buildTypeScriptClassLoader("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";

export interface Named {
    getName(): string;
    other(): void;
}

@Introspected({ classes: [Named] })
export class Imports {
}
''').loadClass('app.$app_Named$Introspection').newInstance()).propertyNames as List == ["name"]
    }

    void "a class with many properties and methods, each annotated"() {
        given:
        int properties = 120
        int methods = 60
        BeanIntrospection introspection = buildBeanIntrospection("app", "Massive", """
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";

export const Numbered = annotation<{ value: string }>();

@Introspected
export class Massive {
    constructor(${(0..<properties).collect { "@Numbered(\"f$it\") readonly f$it: string" }.join(", ")}) {
    }

    ${(0..<methods).collect { "@Numbered(\"m$it\") @Executable m$it(): void { }" }.join("\n    ")}
}
""")
        def bean = introspection.instantiate((0..<properties).collect { "v$it" } as Object[])

        expect:
        introspection.beanProperties.size() == properties
        introspection.beanMethods.size() == methods
        introspection.beanProperties.every { it.stringValue("app.Numbered").get() == it.name }
        (0..<properties).every { introspection.getRequiredProperty("f$it", String).get(bean) == "v$it" }
    }

    void "the annotations of a configuration class and of one written as an interface are part of its introspection"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { AccessorsStyle, Introspected } from "java:io.micronaut.core.annotation";
import { NotBlank, NotNull } from "java:jakarta.validation.constraints";
import { provided } from "micronaut";
import type { int } from "micronaut";

@ConfigurationProperties("foo.bar")
export class ValidatedConfig {
    @NotNull
    url = "";
    @NotBlank
    name = "";
}

@ConfigurationProperties("foo.ctor")
export class ConstructorConfig {
    constructor(@NotBlank readonly host: string, readonly serverPort: int) {
    }
}

@ConfigurationProperties("foo.getters")
export abstract class GetterConfig {
    @NotNull
    getUrl(): string {
        return provided();
    }
}

@ConfigurationProperties("foo.read")
@AccessorsStyle({ readPrefixes: ["read"] })
export abstract class ReadConfig {
    @NotNull
    readUrl(): string {
        return provided();
    }
}
''')
        Closure<BeanIntrospection> introspection = { String name -> (BeanIntrospection) classLoader.loadClass("app.\$$name\$Introspection").newInstance() }

        expect:
        introspection("ValidatedConfig").getIndexedProperties(Constraint)*.name as Set == ["url", "name"] as Set
        introspection("ConstructorConfig").constructorArguments*.name == ["host", "serverPort"]
        introspection("ConstructorConfig").getIndexedProperties(Constraint)*.name == ["host"]
        introspection("GetterConfig").getProperty("url").get().isReadOnly()
        introspection("ReadConfig").getProperty("url").get().isReadOnly()
    }
}
