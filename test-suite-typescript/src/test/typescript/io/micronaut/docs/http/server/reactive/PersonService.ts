import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

// The Java example takes io.micronaut.docs.ioc.beans.Person, which belongs to the examples of bean introspection.
@Serdeable
export class Person {
    age: int = 18;

    constructor(public name: string) {
    }
}

@Singleton
export class PersonService {
    findByName(name: string): Person {
        return new Person(name);
    }
}
