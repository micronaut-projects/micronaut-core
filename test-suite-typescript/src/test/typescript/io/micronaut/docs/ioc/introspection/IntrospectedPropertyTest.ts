import { BeanIntrospection } from "java:io.micronaut.core.beans";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { User } from "./User";

@MicronautTest
export class IntrospectedPropertyTest {

    @Test
    testJacksonPropertyMetadata(): void {
        const introspection = BeanIntrospection.getIntrospection(User);
        const property = introspection.getRequiredProperty("displayName", JavaString);

        Assertions.assertEquals("display_name", property.stringValue("io.micronaut.core.annotation.Introspected$Property", "name").orElseThrow());
    }
}
