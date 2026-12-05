import { Introspected } from "java:io.micronaut.core.annotation";
import { IllegalArgumentException } from "java:java.lang";
import type { int } from "micronaut";

// tag::class[]
@Introspected({
    builder: Introspected.IntrospectionBuilder({
        builderClass: PersonBuilder
    })
})
export class Person {
    constructor(readonly name: string, readonly age: int) {
    }

    static builder(): PersonBuilder {
        return new PersonBuilder();
    }
}

export class PersonBuilder {
    #name: string | null = null;
    #age: int = 0;

    name(name: string): PersonBuilder {
        this.#name = name;
        return this;
    }

    age(age: int): PersonBuilder {
        this.#age = age;
        return this;
    }

    build(): Person {
        if (this.#name === null) {
            throw new IllegalArgumentException("A name is required");
        }
        if (this.#age < 1) {
            throw new IllegalArgumentException("Age must be a positive number");
        }
        return new Person(this.#name, this.#age);
    }
}
// end::class[]
