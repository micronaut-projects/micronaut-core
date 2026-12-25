import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Greeter } from "./greeter";

// A bean of the application, written in TypeScript in another source set, is given to the test as it is given to
// a bean: on the loop of the test it is the JavaScript object of the class.
// tag::test[]
@MicronautTest
export class GreeterTest {
    constructor(private readonly greeter: Greeter) {
    }

    @Test
    greets(): void {
        Assertions.assertEquals("Hello Sam", this.greeter.greet("Sam"));
        Assertions.assertTrue(this.greeter instanceof Greeter);
    }

    @Test
    async greetsLater(): Promise<void> {
        Assertions.assertEquals("Hello Sam", await this.greeter.greetLater("Sam"));
    }
}
// end::test[]
