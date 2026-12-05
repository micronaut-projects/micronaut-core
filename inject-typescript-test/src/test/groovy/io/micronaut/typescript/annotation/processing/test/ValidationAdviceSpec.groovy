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

import io.micronaut.inject.BeanDefinition

/**
 * The methods of TypeScript classes that are validated: those with constraints alone.
 */
class ValidationAdviceSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String VALIDATED = "io.micronaut.validation.Validated"

    void "only the constrained method of a bean is validated"() {
        given:
        BeanDefinition definition = buildInterceptedBeanDefinition("app", "MyBean", '''
import { Singleton } from "java:jakarta.inject";
import { NotBlank } from "java:jakarta.validation.constraints";

@Singleton
export class MyBean {
    constrained(@NotBlank name: string): string {
        return name;
    }

    notConstrained(name: string): string {
        return name;
    }
}
''')

        expect:
        definition.getRequiredMethod("constrained", String).hasAnnotation(VALIDATED)
        definition.findMethod("notConstrained", String).isEmpty()
    }

    void "only the constrained method of a class the framework implements is validated, #form"() {
        given:
        BeanDefinition definition = buildIntroducedBeanDefinition("app", "MyBean", '''
import { Stub } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { NotBlank } from "java:jakarta.validation.constraints";
import { provided } from "micronaut";

@Stub
export abstract class MyBean {
''' + methods + '''
}
''')

        expect:
        definition.getRequiredMethod("constrained", String).hasAnnotation(VALIDATED)
        !definition.getRequiredMethod("notConstrained", String).hasAnnotation(VALIDATED)

        where:
        form             | methods
        "that has bodies" | '''
    constrained(@NotBlank name: string): string {
        return provided();
    }

    notConstrained(name: string): string {
        return provided();
    }
'''
        "that has none"   | '''
    // @ts-ignore a decorator of an abstract method
    abstract constrained(@NotBlank name: string): string;

    abstract notConstrained(name: string): string;
'''
    }

    void "the constraints of a method are those of the #supertype too, #form"() {
        given:
        java('''
package beside;

import jakarta.validation.constraints.NotBlank;

public interface JavaParent {

    String constrained(@NotBlank String name);

    String notConstrained(String name);
}
''')
        BeanDefinition definition = buildIntroducedBeanDefinition("app", "MyBean", '''
import type { JavaParent } from "java:beside";
import { Stub } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { NotBlank } from "java:jakarta.validation.constraints";
import { provided } from "micronaut";

export abstract class Parent {
    constrained(@NotBlank name: string): string {
        return provided();
    }

    notConstrained(name: string): string {
        return provided();
    }
}

@Stub
export abstract class MyBean HERITAGE {
BODY
}
'''.replace("HERITAGE", heritage).replace("BODY", body))

        expect:
        definition.getRequiredMethod("constrained", String).hasAnnotation(VALIDATED)
        !definition.getRequiredMethod("notConstrained", String).hasAnnotation(VALIDATED)

        where:
        supertype        | form               | heritage                | body
        "superclass"     | "inherited"        | "extends Parent"        | ""
        "superclass"     | "overridden"       | "extends Parent"        | OVERRIDDEN
        "Java interface" | "implemented"      | "implements JavaParent" | OVERRIDDEN
    }

    void "a method of a bean that overrides a constrained method is validated"() {
        given:
        BeanDefinition definition = buildInterceptedBeanDefinition("app", "MyBean", '''
import { Singleton } from "java:jakarta.inject";
import { NotBlank } from "java:jakarta.validation.constraints";

export abstract class Parent {
    constrained(@NotBlank name: string): string {
        return "parent " + name;
    }

    inherited(@NotBlank name: string): string {
        return name;
    }

    notConstrained(name: string): string {
        return name;
    }
}

@Singleton
export class MyBean extends Parent {
    override constrained(name: string): string {
        return name;
    }
}
''')

        expect:
        definition.getRequiredMethod("constrained", String).hasAnnotation(VALIDATED)
        definition.getRequiredMethod("inherited", String).hasAnnotation(VALIDATED)
        definition.findMethod("notConstrained", String).isEmpty()
    }

    private static final String OVERRIDDEN = '''
    constrained(name: string): string {
        return provided();
    }

    notConstrained(name: string): string {
        return provided();
    }
'''
}
