import { BeanIntrospection } from "java:io.micronaut.core.beans";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Person } from "./Person";

@MicronautTest({ startApplication: false })
export class PersonSpec {

    @Test
    testPersonIntrospection(): void {
        // tag::usage[]
        const introspection = BeanIntrospection.getIntrospection(Person);
        const person = introspection.instantiate("John", 42);

        Assertions.assertEquals("John", person.name);
        Assertions.assertEquals(42, person.age);
        // end::usage[]
    }
}
