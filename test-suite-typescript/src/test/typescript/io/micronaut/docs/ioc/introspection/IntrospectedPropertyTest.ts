import { Introspected } from "java:io.micronaut.core.annotation";
import { BeanIntrospection } from "java:io.micronaut.core.beans";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Book } from "./Book";
import { User } from "./User";

@MicronautTest
export class IntrospectedPropertyTest {

    @Test
    testIntrospectedPropertyMetadata(): void {
        // tag::metadata[]
        const introspection = BeanIntrospection.getIntrospection(Book);
        const property = introspection.getRequiredProperty("title", JavaString);
        const externalName = property.stringValue(Introspected.Property, "name");
        // end::metadata[]

        Assertions.assertEquals("book_title", externalName.orElseThrow());
    }

    @Test
    testJacksonPropertyMetadata(): void {
        const introspection = BeanIntrospection.getIntrospection(User);
        const property = introspection.getRequiredProperty("displayName", JavaString);

        Assertions.assertEquals("display_name", property.stringValue(Introspected.Property, "name").orElseThrow());
    }
}
