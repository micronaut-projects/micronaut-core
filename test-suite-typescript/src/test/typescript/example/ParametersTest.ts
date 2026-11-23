import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { ParameterizedTest } from "java:org.junit.jupiter.params";
import { CsvSource, ValueSource } from "java:org.junit.jupiter.params.provider";
import { Greeter } from "./greeter";

// A test method is given its arguments by JUnit, and its beans by Micronaut Test.
// tag::test[]
@MicronautTest
export class ParametersTest {
    @ParameterizedTest
    @ValueSource({ strings: ["Ada", "Sam"] })
    greetsByName(name: string, greeter: Greeter): void {
        Assertions.assertEquals("Hello " + name, greeter.greet(name));
    }

    @ParameterizedTest
    @CsvSource(["Ada, 3", "Grace, 5"])
    async countsLetters(name: string, letters: number): Promise<void> {
        await Promise.resolve();
        Assertions.assertTrue(letters === name.length);
    }

    @Test
    isGivenABean(greeter: Greeter): void {
        Assertions.assertTrue(greeter instanceof Greeter);
        Assertions.assertEquals("Hello Sam", greeter.greet("Sam"));
    }
}
// end::test[]
