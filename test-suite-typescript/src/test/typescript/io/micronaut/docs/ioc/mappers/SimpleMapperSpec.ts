import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { ContactForm } from "./ContactForm";
import { ContactMappers } from "./ContactMappers";

@MicronautTest
@Property({ name: "spec.name", value: "SimpleMapperSpec" })
export class SimpleMapperSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testSimpleMappers(): void {
        // tag::mappers[]
        const contactMappers = this.context.getBean(ContactMappers);

        const contactEntity = contactMappers.toEntity(new ContactForm("John", "Snow"));
        Assertions.assertEquals("John", contactEntity.firstName);
        Assertions.assertEquals("Snow", contactEntity.lastName);
        // end::mappers[]
    }
}
