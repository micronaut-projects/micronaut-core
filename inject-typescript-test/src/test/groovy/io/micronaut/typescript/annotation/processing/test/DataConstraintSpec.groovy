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
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.core.reflect.InstantiationUtils
import io.micronaut.inject.ProxyBeanDefinition
import io.micronaut.validation.Validated
import io.micronaut.validation.validator.DefaultValidatorConfiguration
import io.micronaut.validation.validator.Validator
import jakarta.validation.ConstraintViolationException
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.valueextraction.Unwrapping

import java.time.LocalDate

/**
 * Data classes created with nothing, data classes that extend others, and the constraints on what they and the methods
 * of beans are given and return.
 */
class DataConstraintSpec extends AbstractTypeScriptTypeElementSpec {

    private Validator validator(ApplicationContext context, String... names) {
        Map<Class, BeanIntrospection> introspections = names.collectEntries { [context.classLoader.loadClass("app." + it), getIntrospection(context, "app." + it)] }
        def configuration = new DefaultValidatorConfiguration()
        // the class loader of a specification has no index of the introspections
        configuration.setBeanIntrospector(Stub(BeanIntrospector) {
            findIntrospection(_) >> { Class type -> Optional.ofNullable(introspections[type]) }
        })
        return configuration.validator
    }

    void "a data class whose properties all have a default is created with nothing"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export class Customer {
    firstName: string = "unknown";
    lastName: string | null = null;
}

@Introspected
export class Data {
    customers: Map<string, Customer> = new Map();
    count: int = 5;
    label: string = "root";
    enabled: boolean = true;
}

@Introspected
export class Person {
    constructor(readonly name: string, readonly age: int = 25) {
    }
}

@Singleton
export class Reader {
    read(data: Data): string {
        return `${data.count} ${data.label} ${data.enabled} ${data.customers.size}`;
    }
}
''')
        Class<?> type = context.classLoader.loadClass("app.Data")
        def reader = getBean(context, "app.Reader")

        when: "the class by its constructor, and by its introspection"
        def data = InstantiationUtils.instantiate(type)
        def introspected = getIntrospection(context, "app.Data").instantiate()

        then: "Java has the literals; what another expression gives is known to JavaScript, which starts the object with it"
        [data, introspected].each {
            assert it.count == 5
            assert it.label == "root"
            assert it.enabled
            assert reader.read(it) == "5 root true 0"
        }

        when:
        data.count = 7

        then: "and what Java changed reaches JavaScript"
        reader.read(data) == "7 root true 0"

        when:
        def customer = InstantiationUtils.instantiate(context.classLoader.loadClass("app.Customer"))
        def person = getIntrospection(context, "app.Person")

        then:
        customer.firstName == "unknown"
        customer.lastName == null
        person.constructorArguments*.name == ["name", "age"]
        person.instantiate("John", 30).age == 30

        cleanup:
        context.close()
    }

    void "a data class has the properties of the classes it extends, also one of a plain class between them"() {
        given:
        java('''
package versions;

import java.util.List;

public interface VersionedObject {
    String getApiVersion();

    String getKind();

    boolean isEnabled();

    List<String> getLabels();

    default String describe() {
        return getKind() + "/" + getApiVersion();
    }
}
''')
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { VersionedObject } from "java:versions";
import type { int } from "micronaut";

@Introspected
export class Animal {
    constructor(readonly name: string) {
    }
}

@Introspected
export class Cat extends Animal {
    constructor(name: string, readonly lives: int = 9) {
        super(name);
    }
}

@Introspected
export class Kitten extends Cat {
    constructor(name: string, lives: int) {
        super(name, lives);
    }
}

@Introspected
export class Base {
    a: int = 1;
    b: int = 2;
}

@Introspected
export class Sub extends Base {
    override a: int = 3;
    c: int = 4;

    describe(): string {
        return `${this.a} ${this.b} ${this.c}`;
    }
}

@Introspected
export class CustomObject implements VersionedObject.Required {
    constructor(readonly apiVersion: string, readonly kind: string, readonly enabled: boolean = true, readonly labels: string[] = []) {
    }

    getApiVersion(): string {
        return this.apiVersion;
    }

    getKind(): string {
        return this.kind;
    }

    isEnabled(): boolean {
        return this.enabled;
    }

    getLabels(): string[] {
        return this.labels;
    }
}

@Introspected
export class Response<T> {
    constructor(readonly result: T, readonly items: T[] = []) {
    }
}

@Singleton
export class Reader {
    read(cat: Cat): string {
        return `${cat.constructor.name} ${cat.name} ${cat.lives}`;
    }

    create(): Cat {
        return new Kitten("Felix", 7);
    }
}
''')
        def introspection = { String name -> getIntrospection(context, "app." + name) }
        def reader = getBean(context, "app.Reader")

        when:
        def cat = introspection("Cat").instantiate("Tom", 3)
        def kitten = introspection("Kitten").instantiate("Kit", 1)
        def sub = introspection("Sub").instantiate()
        def object = introspection("CustomObject").instantiate("custom.test.io/v1", "CustomObject", false, ["a", "b"])
        def response = introspection("Response").instantiate("ok", ["a", "b"])

        then: "the properties of the base come first"
        introspection("Cat").constructorArguments*.name == ["name", "lives"]
        introspection("Cat").propertyNames == ["name", "lives"] as String[]
        introspection("Kitten").propertyNames == ["name", "lives"] as String[]
        context.classLoader.loadClass("app.Animal").isInstance(cat)
        cat.name == "Tom"
        kitten.lives == 1
        reader.read(cat) == "Cat Tom 3"
        reader.read(kitten) == "Kitten Kit 1"
        reader.create().name == "Felix"
        context.classLoader.loadClass("app.Kitten").isInstance(reader.create())

        and: "a property that is declared again keeps its place"
        introspection("Sub").propertyNames == ["a", "b", "c"] as String[]
        [sub.a, sub.b, sub.c] == [3, 2, 4]
        sub.describe() == "3 2 4"

        and: "the getters of a Java interface"
        context.classLoader.loadClass("versions.VersionedObject").isInstance(object)
        !object.enabled
        object.labels == ["a", "b"]
        object.describe() == "CustomObject/custom.test.io/v1"

        and: "a type variable"
        introspection("Response").beanType.typeParameters*.name == ["T"]
        introspection("Response").beanType.getMethod("getResult").genericReturnType.typeName == "T"
        introspection("Response").beanType.getMethod("getItems").genericReturnType.typeName == "java.util.List<T>"
        response.result == "ok"
        response.items == ["a", "b"]

        cleanup:
        context.close()
    }

    void "the constraints on the properties of a data class, with their members"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { AssertFalse, AssertTrue, DecimalMax, DecimalMin, Digits, Email, Future, Max, Min, NotBlank, Past, Pattern, Size } from "java:jakarta.validation.constraints";
import { Unwrapping } from "java:jakarta.validation.valueextraction";
import { Serializable } from "java:java.io";
import type { LocalDate } from "java:java.time";
import type { int } from "micronaut";

@Introspected
export class Options {
    @Size({ min: 3, max: 8, message: "title size" })
    @Pattern({ regexp: "[a-z]+", flags: [Pattern.Flag.CASE_INSENSITIVE], message: "letters" })
    title: string = "Xray";

    @Min(0) @Max(9)
    count: int = 0;

    @DecimalMin({ value: "0.10", inclusive: false }) @DecimalMax("9.99") @Digits({ integer: 1, fraction: 2 })
    price: string = "0.11";

    @AssertTrue
    enabled: boolean = true;

    @AssertFalse()
    disabled: boolean = false;

    @Email({ regexp: ".*@example[.]com", flags: [Pattern.Flag.CASE_INSENSITIVE] })
    email: string = "ALICE@EXAMPLE.COM";

    @Past
    before: LocalDate | null = null;

    @Future
    after: LocalDate | null = null;

    unchecked: string = " ";
}

@Introspected
export class Grouped {
    @NotBlank({ message: "selected group", groups: [Serializable], payload: [Unwrapping.Skip] })
    name: string = "";
}
''')
        def introspection = getIntrospection(context, "app.Options")
        def validator = validator(context, "Options", "Grouped")
        def options = introspection.instantiate()
        options.before = LocalDate.of(2000, 1, 1)
        options.after = LocalDate.of(2999, 1, 1)
        def violated = { validator.validate(introspection, options)*.propertyPath*.toString().sort() }

        expect:
        violated() == []
        introspection.getRequiredProperty("title", String).annotationMetadata.getAnnotationValuesByType(Pattern).size() == 1
        !introspection.getRequiredProperty("unchecked", String).hasAnnotation(NotBlank)

        when:
        def messages = ["123", "hello", "xx"].collect { title ->
            options.title = title
            validator.validate(introspection, options)*.message.toSet()
        }

        then:
        messages == [["letters"] as Set, [] as Set, ["title size"] as Set]

        when: "what is at the edge and not included"
        options.title = "Xray"
        options.price = "0.10"

        then:
        violated() == ["price"]

        when:
        options.price = "12.345"
        options.count = -1
        options.enabled = false
        options.disabled = true
        options.email = "invalid"
        options.before = LocalDate.of(2999, 1, 1)
        options.after = LocalDate.of(2000, 1, 1)

        then:
        violated() == ["after", "before", "count", "disabled", "email", "enabled", "price", "price"]

        when: "the groups and the payload of a constraint"
        def grouped = getIntrospection(context, "app.Grouped")
        def metadata = grouped.getRequiredProperty("name", String).annotationMetadata
        def empty = grouped.instantiate()

        then:
        metadata.classValues("jakarta.validation.constraints.NotBlank", "groups").toList() == [Serializable]
        metadata.classValues("jakarta.validation.constraints.NotBlank", "payload").toList() == [Unwrapping.Skip]
        validator.validate(grouped, empty).isEmpty()
        validator.validate(grouped, empty, Serializable)*.message == ["selected group"]

        cleanup:
        context.close()
    }

    void "the remaining constraints, and constraints that cascade"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Valid } from "java:jakarta.validation";
import { FutureOrPresent, Negative, NegativeOrZero, NotBlank, NotEmpty, NotNull, Null, PastOrPresent, Positive, PositiveOrZero } from "java:jakarta.validation.constraints";
import type { LocalDate } from "java:java.time";
import type { int } from "micronaut";

@Introspected
export class Remaining {
    @NotNull required: string | null = "ready";
    @Null absent: string | null = null;
    @NotEmpty items: string[] = ["a"];
    @Positive positive: int = 1;
    @PositiveOrZero nonnegative: int = 0;
    @Negative negative: int = -1;
    @NegativeOrZero nonpositive: int = 0;
    @PastOrPresent before: LocalDate | null = null;
    @FutureOrPresent after: LocalDate | null = null;
}

@Introspected
export class Address {
    constructor(@NotBlank public street: string) {
    }
}

@Introspected
export class Person {
    constructor(@Valid public address: Address) {
    }
}
''')
        def validator = validator(context, "Remaining", "Address", "Person")
        def introspection = getIntrospection(context, "app.Remaining")
        def remaining = introspection.instantiate()
        remaining.items = ["a"]
        remaining.before = LocalDate.now()
        remaining.after = LocalDate.now()

        expect:
        validator.validate(introspection, remaining).isEmpty()

        when:
        remaining.required = null
        remaining.absent = "present"
        remaining.items = []
        remaining.positive = 0
        remaining.nonnegative = -1
        remaining.negative = 0
        remaining.nonpositive = 1
        remaining.before = LocalDate.of(2999, 1, 1)
        remaining.after = LocalDate.of(2000, 1, 1)

        then:
        validator.validate(introspection, remaining)*.propertyPath*.toString().toSet() ==
            ["required", "absent", "items", "positive", "nonnegative", "negative", "nonpositive", "before", "after"] as Set

        when:
        def person = getIntrospection(context, "app.Person")
        def address = getIntrospection(context, "app.Address").instantiate("Main Street")
        def living = person.instantiate(address)

        then:
        person.getRequiredProperty("address", address.class).hasAnnotation("jakarta.validation.Valid")
        validator.validate(person, living).isEmpty()

        when:
        address.street = " "
        def violations = validator.validate(person, living)

        then:
        violations*.propertyPath*.toString() == ["address.street"]
        violations*.message == ["must not be blank"]

        cleanup:
        context.close()
    }

    void "what a method returns, what a constructor takes and what an inherited method takes is validated"() {
        given:
        java('''
package contracts;

import jakarta.validation.constraints.NotBlank;

public interface Naming {
    String rename(@NotBlank String name);

    default String again(@NotBlank String name) {
        return rename(name);
    }
}
''')
        ApplicationContext context = buildContext('''
import { Executable, Property } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Min, NotBlank, Size } from "java:jakarta.validation.constraints";
import { Validated } from "java:io.micronaut.validation";
import type { Naming } from "java:contracts";
import type { int } from "micronaut";

@Singleton
export class Returning {
    @NotBlank
    name(value: string): string {
        return value;
    }

    @Min(3)
    count(value: int): int {
        return value;
    }
}

@Singleton
export class Limited {
    constructor(@Property({ name: "limited.name" }) @NotBlank private readonly name: string) {
    }

    read(): string {
        return this.name;
    }
}

@Singleton
export class Names implements Naming.Required {
    rename(name: string): string {
        return `[${name}]`;
    }
}

export class Base {
    trim(@Size({ min: 2 }) name: string): string {
        return name;
    }
}

@Singleton
export class Derived extends Base {
    override trim(name: string): string {
        return `<${name}>`;
    }
}

@Singleton
@Validated
export class Marked {
    @Executable
    take(@NotBlank name: string): string {
        return name;
    }
}
''', ["limited.name": "", "micronaut.server.port": -1], true)
        def violated = { Closure<?> call ->
            try {
                call()
                return []
            } catch (ConstraintViolationException e) {
                return e.constraintViolations*.propertyPath*.toString().sort()
            }
        }
        def returning = getBean(context, "app.Returning")
        def names = getBean(context, "app.Names")
        def derived = getBean(context, "app.Derived")

        expect:
        returning.name("x") == "x"
        violated { returning.name("") } == ["name.<return value>"]
        returning.count(3) == 3
        violated { returning.count(2) } == ["count.<return value>"]

        and: "a class whose methods have constraints is advised, if it is a bean"
        getBeanDefinition(context, "app.Marked") instanceof ProxyBeanDefinition
        getBeanDefinition(context, "app.Returning").findMethod("name", String).get().hasStereotype(Validated)
        buildBeanDefinition("app", "Unused", '''
import { NotNull } from "java:jakarta.validation.constraints";

export class Unused {
    parse(@NotNull text: string): string {
        return text;
    }
}
''') == null

        and: "the constraints of a Java method it implements, and of a method it overrides"
        names.rename("a") == "[a]"
        violated { names.rename("") } == ["rename.name"]
        names.again("a") == "[a]"
        violated { names.again("") }.size() == 1
        derived.trim("ab") == "<ab>"
        violated { derived.trim("a") } == ["trim.name"]
        violated { getBean(context, "app.Marked").take("") } == ["take.name"]

        when:
        getBean(context, "app.Limited")

        then:
        Exception refused = thrown()
        refused.cause.message.contains("app.Limited.name - must not be blank")

        cleanup:
        context.close()
    }
}
