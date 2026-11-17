import { UriMatchTemplate } from "java:io.micronaut.http.uri";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Collections } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class UriTemplateTest {
    @Test
    testUriTemplate(): void {
        // tag::match[]
        const template = UriMatchTemplate.of("/hello/{name}");

        Assertions.assertTrue(template.match("/hello/John").isPresent()); // <1>
        Assertions.assertEquals("/hello/John", template.expand( // <2>
            Collections.singletonMap("name", "John")
        ));
        // end::match[]
    }
}
