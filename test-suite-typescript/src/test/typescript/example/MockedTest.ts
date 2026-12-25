import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { MockBean } from "java:io.micronaut.test.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Greeter } from "./greeter";

// A bean of the application is replaced for the tests of one class.
// tag::test[]
@MicronautTest
export class MockedTest {
    constructor(private readonly greeter: Greeter) {
    }

    @MockBean(Greeter)
    mocked(): Greeter {
        const mock = new Greeter();
        mock.greet = (name) => `Mocked ${name}`;
        return mock;
    }

    @Test
    isGivenTheMock(): void {
        Assertions.assertEquals("Mocked Sam", this.greeter.greet("Sam"));
    }
}
// end::test[]
