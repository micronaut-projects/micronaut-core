import { BeanIntrospection } from "java:io.micronaut.core.beans";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { IllegalArgumentException } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Person } from "./Person";

@MicronautTest({ startApplication: false })
export class IntrospectionBuilderSpec {

    @Test
    testIntrospectionBuilder(): void {
        // tag::builder[]
        const introspection = BeanIntrospection.getIntrospection(Person);
        const builder = introspection.builder();
        const person = builder
            .with("age", 25)
            .with("name", "Fred")
            .build();
        // end::builder[]
        const expected = Person.builder().name("Fred").age(25).build();
        Assertions.assertEquals(expected.name, person.name);
        Assertions.assertEquals(expected.age, person.age);
        // the builder makes the person, and refuses one without an age
        Assertions.assertTrue(introspection.hasBuilder());
        Assertions.assertThrows(IllegalArgumentException, () => introspection.builder().with("name", "Fred").build());
    }
}
