import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Upper } from "./interfaces";

// A class that is merged with an interface of its name has the default methods of the Java interface it extends.
@MicronautTest
export class InterfacesTest {
    @Inject
    private upper!: Upper;

    @Test
    callsADefaultMethodOnItself(): void {
        Assertions.assertEquals("SAM", this.upper.apply("Sam"));
        Assertions.assertEquals("SAM!", this.upper.loud().apply("Sam"));
    }
}
