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
import io.micronaut.core.util.Toggleable

/**
 * What Java sees of a class whose objects are data when Java creates the object: where Micronaut binds the
 * configuration to one, or instantiates one through its introspection. No JavaScript runs then, so the Java type
 * itself has to know what the class says of a new object.
 */
class CreatedByJavaSpec extends AbstractTypeScriptTypeElementSpec {

    void "a field starts as the literal the class writes"() {
        given:
        ApplicationContext context = buildContext('''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@ConfigurationProperties("shop")
export class Shop {
    enabled: boolean = true;
    limit: int = 10;
    discount: int = -5;
    ratio: number = 1.5;
    name: string = "corner";
    city: string | null = null;
}

@Singleton
export class Reader {
    constructor(private readonly shop: Shop) {
    }

    read(): string {
        return [this.shop.enabled, this.shop.limit, this.shop.discount, this.shop.ratio, this.shop.name, this.shop.city].join(" ");
    }
}
''', ["shop.city": "Bonn", "shop.limit": "20"])
        def shop = getBean(context, "app.Shop")

        expect: "Java reads what the class wrote, where the configuration says nothing"
        shop.isEnabled()
        shop.getLimit() == 20
        shop.getDiscount() == -5
        shop.getRatio() == 1.5d
        shop.getName() == "corner"
        shop.getCity() == "Bonn"

        and: "and so does the copy TypeScript is given"
        getBean(context, "app.Reader").read() == "true 20 -5 1.5 corner Bonn"

        cleanup:
        context.close()
    }

    void "an object the introspection instantiates has the fields the class wrote"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class Person {
    age: int = 18;

    constructor(public name: string) {
    }
}
''')
        def person = new CompiledIntrospector(context.classLoader).getIntrospection(context.classLoader.loadClass("app.Person")).instantiate("John")

        expect:
        person.getName() == "John"
        person.getAge() == 18

        cleanup:
        context.close()
    }

    void "a private constructor still says what an object is created with"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Introspected
export class Label {
    private constructor(readonly text: string) {
    }

    static of(text: string): Label {
        return new Label(text);
    }

    describe(): string {
        return "text=" + this.text;
    }
}

@Singleton
export class Labels {
    make(text: string): Label {
        return Label.of(text);
    }

    read(label: Label): string {
        return label.describe();
    }
}
''')
        def labels = getBean(context, "app.Labels")

        when: "the copy Java has is handed back to TypeScript"
        def label = labels.make("fragile")

        then: "the object created from it has what the constructor is given"
        label.getText() == "fragile"
        labels.read(label) == "text=fragile"

        cleanup:
        context.close()
    }

    void "a data class that implements a Java interface is one to Java"() {
        given:
        ApplicationContext context = buildContext('''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Toggleable } from "java:io.micronaut.core.util";

@ConfigurationProperties("engine")
export class EngineConfiguration implements Toggleable {
    enabled: boolean = true;

    isEnabled(): boolean {
        return this.enabled;
    }
}
''', ["engine.enabled": "false"])
        def configuration = getBean(context, "app.EngineConfiguration")

        expect:
        configuration instanceof Toggleable
        !((Toggleable) configuration).isEnabled()

        cleanup:
        context.close()
    }

    void "the constructor of a class the configuration is bound to is given the configuration"() {
        given:
        ApplicationContext context = buildContext('''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@ConfigurationProperties("engine.crank-shaft")
export class CrankShaft {
    constructor(readonly rodLength: number | null) {
    }
}

@ConfigurationProperties("engine")
export class EngineConfig {
    constructor(@Bindable({ defaultValue: "Ford" }) readonly manufacturer: string, readonly cylinders: int, readonly crankShaft: CrankShaft) {
    }
}

@Singleton
export class Engine {
    constructor(private readonly config: EngineConfig) {
    }

    describe(): string {
        return `${this.config.manufacturer} V${this.config.cylinders} ${this.config.crankShaft.rodLength}`;
    }
}
''', ["engine.cylinders": "8", "engine.crank-shaft.rod-length": "7.5"])
        def config = getBean(context, "app.EngineConfig")

        expect: "a property of the constructor is a value of the configuration, and another configuration class is the bean"
        config.getManufacturer() == "Ford"
        config.getCylinders() == 8
        config.getCrankShaft().getRodLength() == 7.5d
        getBean(context, "app.Engine").describe() == "Ford V8 7.5"

        cleanup:
        context.close()
    }
}
