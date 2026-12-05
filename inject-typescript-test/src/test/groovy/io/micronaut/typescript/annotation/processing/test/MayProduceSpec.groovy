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

import io.micronaut.aop.Intercepted
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.processing.BeanDefinitionCreatorFactory

/**
 * Whether a bean definition may be written for a TypeScript class, as {@code BeanDefinitionCreatorFactory.mayProduce}
 * tells from the element of the class, against the definitions the build writes.
 */
class MayProduceSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, Introduction } from "java:io.micronaut.aop";
import { Bean, ConfigurationProperties, Executable, Factory, Property, Value } from "java:io.micronaut.context.annotation";
import { ApplicationEventListener } from "java:io.micronaut.context.event";
import { Vetoed } from "java:io.micronaut.core.annotation";
import { Stub } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { Runnable } from "java:java.lang";
import { Inject, Named, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Logged = annotation(Around);
export const ListenerAdvice = annotation(Introduction({ interfaces: ApplicationEventListener }), Executable);

'''

    private static final String ADVISED_AND_INTRODUCED = "@ListenerAdvice @Logged @Singleton export class Test { run(): void {} }"

    private boolean mayProduce(String code) {
        return buildClassElement("app", IMPORTS + code, "Test") { ClassElement element -> BeanDefinitionCreatorFactory.mayProduce(element) }
    }

    // the definitions written for the class Test, those of what a factory makes among them
    private Map<String, BeanDefinition> definitions(String code) {
        return buildBeanDefinitions("app", IMPORTS + code).findAll { it.key.startsWith('$Test$') }
    }

    void "mayProduce is #expected for #description and agrees with the definitions the build writes"() {
        expect:
        mayProduce(code) == expected
        !definitions(code).isEmpty() == expected

        where:
        description                                | expected | code
        "a plain class"                            | false    | 'export class Test { name = ""; run(): void {} }'
        "a class with a scope"                     | true     | "@Singleton export class Test {}"
        "a class declared a bean"                  | true     | "@Bean export class Test {}"
        "an executable class"                      | true     | "@Executable export class Test { run(): void {} }"
        "a qualified class"                        | true     | '@Named("test") export class Test {}'
        // a constructor takes no decorator, and its parameters alone make no bean
        "a class whose constructor takes a bean"   | false    | "export class Test { constructor(r: Runnable) {} }"
        "a class with an injected method"          | true     | "export class Test { @Inject set(r: Runnable): void {} }"
        "a class with an injected field"           | true     | "export class Test { @Inject r!: Runnable; }"
        "a class with a value field"               | true     | 'export class Test { @Value("x") x!: string; }'
        "a class with a property field"            | true     | 'export class Test { @Property({ name: "x" }) x!: string; }'
        "an abstract class with an injected field" | false    | "export abstract class Test { @Inject r!: Runnable; }"
        "an abstract executable class"             | false    | "@Executable export abstract class Test { run(): void {} }"
        "a configuration class"                    | true     | '@ConfigurationProperties("test") export class Test { name = ""; }'
        "a factory"                                | true     | "@Factory export class Test {}"
        "an abstract factory, a bean by its scope" | true     | "@Factory export abstract class Test {}"
        "an advised class"                         | true     | "@Logged export class Test { run(): void {} }"
        "an introduced abstract class"             | true     | "@Stub export abstract class Test { abstract run(): string; }"
        "an introduced abstract class with a scope"| true     | "@Stub @Singleton export abstract class Test { abstract run(): string; }"
        "an advised and introduced class"          | true     | ADVISED_AND_INTRODUCED
    }

    void "a factory gets the definitions of the beans it produces"() {
        given:
        String code = "@Factory export class Test { @Bean product(): Product { return new Product(); } }\nexport class Product {}"

        expect:
        mayProduce(code)
        definitions(code).values().any { it.beanType.name == "app.Product" }
    }

    void "an advised and introduced class gets a proxy with both advices"() {
        when:
        Map<String, BeanDefinition> definitions = definitions(ADVISED_AND_INTRODUCED)
        Class<?> proxy = definitions.values()*.beanType.find { Intercepted.isAssignableFrom(it) }

        then:
        proxy.classLoader.loadClass("app.Test").isAssignableFrom(proxy)
        ApplicationEventListener.isAssignableFrom(proxy)
    }

    void "mayProduce leaves out the veto of the build, which writes nothing for a vetoed class"() {
        given:
        String code = "@Vetoed @Singleton export class Test {}"

        expect: "the creator is chosen, and the build skips the class before it is asked to produce"
        mayProduce(code)
        definitions(code).isEmpty()
    }
}
