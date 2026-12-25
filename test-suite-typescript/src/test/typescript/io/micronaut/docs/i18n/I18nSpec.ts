import { MessageSource } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Collections, Locale } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "I18nSpec" })
@MicronautTest({ startApplication: false })
export class I18nSpec {

    @Inject
    private messageSource!: MessageSource;

    @Test
    itIsPossibleToCreateAMessageSourceFromResourceBundle(): void {
        const messageSource = this.messageSource;
        //tag::test[]
        Assertions.assertEquals("Hola", messageSource.getMessage("hello", MessageSource.MessageContext.of(Locale.of("es"))).get());
        Assertions.assertEquals("Hello", messageSource.getMessage("hello", MessageSource.MessageContext.of(Locale.ENGLISH)).get());
        //end::test[]

        Assertions.assertTrue(messageSource.getMessage("hello", Locale.of("es")).isPresent());
        Assertions.assertEquals("Hola", messageSource.getMessage("hello", Locale.of("es")).get());
        Assertions.assertEquals("Hello", messageSource.getMessage("hello", Locale.ENGLISH).get());
        Assertions.assertTrue(messageSource.getMessage("hello", Locale.ENGLISH).isPresent());

        Assertions.assertTrue(messageSource.getMessage("hello.name", Locale.of("es"), "Sergio").isPresent());
        Assertions.assertEquals("Hola Sergio", messageSource.getMessage("hello.name", Locale.of("es"), "Sergio").get());
        Assertions.assertTrue(messageSource.getMessage("hello.name", Locale.ENGLISH, "Sergio").isPresent());
        Assertions.assertEquals("Hello Sergio", messageSource.getMessage("hello.name", Locale.ENGLISH, "Sergio").get());

        Assertions.assertTrue(messageSource.getMessage("hello.name", Locale.of("es"), Collections.singletonMap("0", "Sergio")).isPresent());
        Assertions.assertEquals("Hola Sergio", messageSource.getMessage("hello.name", Locale.of("es"), Collections.singletonMap("0", "Sergio")).get());
        Assertions.assertTrue(messageSource.getMessage("hello.name", Locale.ENGLISH, Collections.singletonMap("0", "Sergio")).isPresent());
        Assertions.assertEquals("Hello Sergio", messageSource.getMessage("hello.name", Locale.ENGLISH, Collections.singletonMap("0", "Sergio")).get());
    }
}
