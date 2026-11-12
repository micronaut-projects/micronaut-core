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
import io.micronaut.context.typescript.JsDataObject
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.serde.SerdeIntrospections
import io.micronaut.serde.config.SerdeConfiguration
import io.micronaut.serde.support.DefaultSerdeIntrospections

import java.util.concurrent.TimeUnit

/**
 * Interfaces and aliases of object types that are data by their shape: they declare properties and no method, and a
 * signature names them. No decorator says so, since neither can carry one.
 */
class ShapeSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String CUSTOMERS = '''\
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export interface Address {
    street: string;
    city: string;
}

interface Person {
    name: string;
    age: int;
}

export interface NewCustomer extends Person {
    readonly email?: string;
    addresses: Address[];
}

export type Receipt = {
    id: int;
    customer: NewCustomer;
    note: string | null;
};

interface Unused {
    x: number;
}

export interface Greeter {
    greet(name: string): string;
}

@Singleton
export class Customers {
    register(customer: NewCustomer): Receipt {
        return {
            id: customer.name.length,
            customer: { ...customer, name: customer.name.toUpperCase() },
            note: customer.email ?? null
        };
    }

    describe(receipt: Receipt): string {
        const plain = Object.getPrototypeOf(receipt) === Object.prototype;
        return `${plain} ${receipt.id} ${receipt.customer.addresses.map(address => address.city).join(",")}`;
    }

    async later(city: string): Promise<Address> {
        await Promise.resolve();
        return { street: "1 Main Street", city };
    }
}
'''

    void "an interface or an object type that a signature names and that has only properties is data"() {
        when:
        Map<String, String> sources = buildStubSources("app", CUSTOMERS)

        then: "its Java type keeps the properties, those of the interfaces it extends included, and is created with all of them"
        sources["app.NewCustomer"].contains("public class NewCustomer implements JsDataObject")
        sources["app.NewCustomer"].contains("public NewCustomer(String name, int age, String email, List<Address> addresses)")
        sources["app.NewCustomer"].contains("public String getName()")
        sources["app.Receipt"].contains("public class Receipt implements JsDataObject")

        and: "an object of it in JavaScript is a plain object"
        sources["app.NewCustomer"].contains("loop.newObject()")
        !sources["app.NewCustomer"].contains("exported(")

        and: "a shape is data because a shape that is data holds it"
        sources["app.Address"].contains("public class Address implements JsDataObject")

        and: "a shape no signature names stays what it was, and so does an interface with a method"
        sources["app.Unused"].contains("public interface Unused")
        sources["app.Person"].contains("public interface Person")
        sources["app.Greeter"].contains("public interface Greeter")
    }

    void "a shape has an introspection without a decorator"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("app", "NewCustomer", CUSTOMERS)

        then:
        introspection.propertyNames as List == ["name", "age", "email", "addresses"]
        introspection.constructorArguments*.name == ["name", "age", "email", "addresses"]
        introspection.getRequiredProperty("email", String).isNullable()
        introspection.getRequiredProperty("email", String).isReadOnly()
        !introspection.getRequiredProperty("name", String).isReadOnly()

        and: "and is written and read as JSON where Micronaut Serialization is used"
        introspection.hasStereotype("io.micronaut.core.annotation.Introspected")
        introspection.hasStereotype("io.micronaut.serde.annotation.Serdeable")
    }

    void "a shape is copied between Java and a plain object of JavaScript"() {
        given:
        ApplicationContext context = buildContext(CUSTOMERS)
        def customers = getBean(context, "app.Customers")
        ClassLoader classLoader = customers.class.classLoader
        def address = classLoader.loadClass("app.Address").newInstance("2 Side Road", "Oslo")
        def customer = classLoader.loadClass("app.NewCustomer").newInstance("Ann", 30, null, [address])

        when: "Java hands a shape to TypeScript and is handed another back"
        def receipt = customers.register(customer)

        then: "what comes back is the Java type of the alias, with what it holds copied too"
        receipt.class.name == "app.Receipt"
        receipt instanceof JsDataObject
        receipt.id == 3
        receipt.note == null
        receipt.customer.class.name == "app.NewCustomer"
        receipt.customer.name == "ANN"
        receipt.customer.age == 30
        receipt.customer.addresses*.city == ["Oslo"]

        and: "TypeScript was given a plain object"
        customers.describe(receipt) == "true 3 Oslo"

        and: "a promise settles with a copy"
        customers.later("Bergen").toCompletableFuture().get(5, TimeUnit.SECONDS).city == "Bergen"

        cleanup:
        context?.close()
    }

    void "a controller takes and returns shapes as JSON"() {
        given:
        ApplicationContext context = buildContext('''\
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";

interface Address {
    street: string;
    city: string;
}

interface NewCustomer {
    name: string;
    age: int;
    addresses: Address[];
}

type Receipt = {
    id: int;
    customer: NewCustomer;
    cities: string[];
};

@Controller("/customers")
export class CustomerController {
    @Post("/")
    create(@Body customer: NewCustomer): Receipt {
        return { id: customer.age + 1, customer, cities: customer.addresses.map(address => address.city) };
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        // Micronaut Serialization finds its introspections by the class path, which a compilation in memory is not on
        BeanIntrospector introspector = new CompiledIntrospector(context.classLoader)
        context.registerSingleton(SerdeIntrospections, new DefaultSerdeIntrospections(context.getBean(SerdeConfiguration)) {
            @Override
            BeanIntrospector getBeanIntrospector() {
                return introspector
            }
        })
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()
        Map customer = [name: "Ann", age: 30, addresses: [[street: "2 Side Road", city: "Oslo"], [street: "1 Main Street", city: "Bergen"]]]

        expect: "interfaces the module keeps to itself are enough for a body and an answer"
        client.retrieve(HttpRequest.POST("/customers", customer), Map) == [id: 31, customer: customer, cities: ["Oslo", "Bergen"]]

        cleanup:
        client?.close()
        context?.close()
    }
}
