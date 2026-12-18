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

class ConstructorSpec extends AbstractTypeScriptTypeElementSpec {

    void "the overload signatures of a constructor are other Java constructors, and the one with every parameter creates the object"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Vehicle", '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected({ constructors: true })
export class Vehicle {
    constructor(make: string, model: string);
    constructor(make: string, model: string, axles: int);
    constructor(readonly make: string, readonly model: string, readonly axles: int = 2) {
    }
}
''')

        then: "the constructor of the body is the one Micronaut instantiates with, marked as Java marks it"
        introspection.constructorArguments*.name == ["make", "model", "axles"]
        introspection.constructor.annotationMetadata.hasAnnotation("io.micronaut.core.annotation.Creator")
        introspection.constructors*.arguments*.length == [3, 2]

        when: "Java creates an object with the shorter one"
        def type = introspection.beanType
        def shorter = type.getConstructor(String, String).newInstance("Subaru", "WRX")
        def byIntrospection = introspection.constructors.find { it.arguments.length == 2 }.instantiate("Subaru", "Impreza")

        then: "what it leaves out starts as the default the body declares"
        shorter.axles == 2
        shorter.model == "WRX"
        byIntrospection.axles == 2
        introspection.instantiate("Subaru", "BRZ", 4).axles == 4
    }

    void "an overload signature with the parameters of the body leaves the decorators of the body to its constructor"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Measure", '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Named } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected({ constructors: true })
export class Measure {
    constructor(amount: string);
    constructor(amount: string, scale: int);
    constructor(@Named("amount") readonly amount: string, @Named("scale") readonly scale: int = 1) {
    }
}
''')

        then: "the overload of as many parameters is the same Java constructor, and says nothing of its parameters"
        introspection.constructorArguments*.name == ["amount", "scale"]
        introspection.constructorArguments.collect { it.annotationMetadata.stringValue("jakarta.inject.Named").orElse(null) } == ["amount", "scale"]
    }

    void "a bean is created with the constructor of the body, and its overload signatures are constructors Java can call"() {
        given:
        ApplicationContext context = buildContext('''\
import { Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Greeter {
    constructor();
    constructor(greeting: string);
    constructor(@Value("${greeting:Hi}") private readonly greeting: string = "Hello") {
    }

    greet(name: string): string {
        return `${this.greeting} ${name}`;
    }
}
''', ["greeting": "Howdy"])

        expect:
        getBean(context, "app.Greeter").greet("Fred") == "Howdy Fred"
        context.classLoader.loadClass("app.Greeter").constructors*.parameterCount.sort() == [0, 1]

        cleanup:
        context.close()
    }

    void "a data class cannot leave out a parameter whose default Java cannot write"() {
        when:
        buildBeanIntrospection("app", "Stamp", '''\
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Stamp {
    constructor();
    constructor(readonly at: string = new Date().toISOString()) {
    }
}
''')

        then:
        RuntimeException e = thrown()
        e.message.contains("The class [app.Stamp] has a constructor without [at], which Java cannot write")
    }
}
