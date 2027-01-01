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
import io.micronaut.context.BeanResolutionContext
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.context.exceptions.DependencyInjectionException
import io.micronaut.core.type.Argument
import io.micronaut.inject.AdvisedBeanType
import io.micronaut.inject.ArgumentInjectionPoint
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ConstructorInjectionPoint
import io.micronaut.inject.FieldInjectionPoint
import io.micronaut.inject.InjectionPoint
import io.micronaut.inject.ValidatedBeanDefinition
import io.micronaut.inject.validation.BeanDefinitionValidator

/**
 * Constraints of what a TypeScript bean is injected with, and of the methods of one.
 */
class ValidatedInjectionSpec extends AbstractTypeScriptTypeElementSpec {

    private static final Map<String, Object> SERVER = ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1]

    private static final String IMPORTS = '''
import { Property, Value } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Max, NotNull, Size } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";
'''

    private static final Map<String, String> BEANS = [
        FieldBean      : IMPORTS + '''
@Singleton
export class FieldBean {
    @Max(20)
    @NotNull
    @Value("${a.number}")
    private number!: int;

    getNumber(): int {
        return this.number;
    }
}
''',
        PropertyBean   : IMPORTS + '''
@Singleton
export class PropertyBean {
    @Max(20)
    @Property({ name: "a.number" })
    private number!: int;

    getNumber(): int {
        return this.number;
    }
}
''',
        SetterBean     : IMPORTS + '''
import { OneObject } from "java:io.micronaut.context.typescript";

@Singleton
@OneObject
export class SetterBean {
    private held: int = 0;

    @Inject
    setNumber(@Max(20) @Value("${a.number}") number: int): void {
        this.held = number;
    }

    getNumber(): int {
        return this.held;
    }
}
''',
        ConstructorBean: IMPORTS + '''
@Singleton
export class ConstructorBean {
    constructor(@Max(20) @Value("${a.number}") private readonly number: int) {
    }

    getNumber(): int {
        return this.number;
    }
}
'''
    ]

    void "a bean whose injected value has a constraint is validated without an introspection: #name"() {
        given:
        BeanDefinition definition = buildBeanDefinition("test", name, BEANS[name])

        expect:
        definition instanceof ValidatedBeanDefinition

        when:
        definition.beanType.classLoader.loadClass("test.\$$name\$Introspection")

        then:
        thrown(ClassNotFoundException)

        when:
        ApplicationContext context = buildContext(BEANS[name], SERVER + ["a.number": 10], true)

        then:
        getBean(context, "app." + name).getNumber() == 10

        cleanup:
        context?.close()

        where:
        name << ["FieldBean", "PropertyBean", "SetterBean", "ConstructorBean"]
    }

    void "a value that breaks the constraint of where it is injected fails the bean: #name"() {
        given:
        ApplicationContext context = buildContext(BEANS[name], SERVER + ["a.number": 40], true)

        when:
        getBean(context, "app." + name)

        then:
        Exception e = thrown()
        String message = e.message + " " + e.cause?.message
        message.contains("must be less than or equal to 20")
        !message.toLowerCase().contains("no bean introspection present")
        (e instanceof DependencyInjectionException) == (name == "ConstructorBean")
        name == "ConstructorBean" || e instanceof BeanInstantiationException

        cleanup:
        context.close()

        where:
        name << ["FieldBean", "PropertyBean", "SetterBean", "ConstructorBean"]
    }

    void "the size of a string of the constructor"() {
        given:
        String source = IMPORTS + '''
@Singleton
export class TestService {
    constructor(@Size({ min: 35, max: 255 }) @Value("${my.test}") private readonly test: string) {
    }

    getTest(): string {
        return this.test;
    }
}
'''

        when:
        ApplicationContext context = buildContext(source, SERVER + ["my.test": "x" * 40], true)

        then:
        getBean(context, "app.TestService").getTest() == "x" * 40

        when:
        context.close()
        context = buildContext(source, SERVER + ["my.test": "too-short"], true)
        getBean(context, "app.TestService")

        then:
        def e = thrown(DependencyInjectionException)
        (e.message + " " + e.cause?.message).toLowerCase().contains("size")

        cleanup:
        context?.close()
    }

    void "a validator is told where the value is injected: #name"() {
        given:
        ApplicationContext context = buildContext(BEANS[name], ["a.number": 40])
        List<List<Object>> validated = []
        List<Object> beans = []
        context.registerSingleton(BeanDefinitionValidator, new BeanDefinitionValidator() {
            @Override
            <T> void validateBeanArgument(BeanResolutionContext resolutionContext, InjectionPoint where, Argument<T> argument, int index, T value) {
                validated << [where, argument.name, value]
            }

            @Override
            <T> void validateBean(BeanResolutionContext resolutionContext, BeanDefinition<T> definition, T bean) {
                beans << bean
            }
        })

        expect:
        getBean(context, "app." + name).getNumber() == 40
        beans.empty
        validated.size() == 1
        point.isInstance(validated[0][0])
        validated[0][1..2] == ["number", 40]

        cleanup:
        context.close()

        where:
        name              | point
        "FieldBean"       | FieldInjectionPoint
        "SetterBean"      | ArgumentInjectionPoint
        "ConstructorBean" | ConstructorInjectionPoint
    }

    void "a constraint of a method makes a bean one with advice and not a validated one, and a class that is no bean none"() {
        given:
        String source = '''
import { Singleton } from "java:jakarta.inject";
import { NotNull } from "java:jakarta.validation.constraints";

export interface Contract {
    parseLong(sequence: string): number;
}
'''
        Closure<String> contract = { String scope -> source + """
$scope
export class DefaultContract implements Contract {
    parseLong(@NotNull sequence: string): number {
        return 0;
    }

    setValues(@NotNull values: string[]): void {
    }

    plain(): string[] {
        return [];
    }
}
""" }

        expect:
        buildBeanDefinition("test", "DefaultContract", contract("")) == null

        when:
        BeanDefinition definition = buildInterceptedBeanDefinition("test", "DefaultContract", contract("@Singleton"))

        then:
        definition instanceof AdvisedBeanType
        !(definition instanceof ValidatedBeanDefinition)
        definition.findMethod("parseLong", String).present
        definition.findMethod("setValues", List).present
        definition.executableMethods.size() == 2
    }
}
