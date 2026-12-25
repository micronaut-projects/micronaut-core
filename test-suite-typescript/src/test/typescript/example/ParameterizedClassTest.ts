import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { AfterParameterizedClassInvocation, BeforeParameterizedClassInvocation, ParameterizedClass } from "java:org.junit.jupiter.params";
import { ValueSource } from "java:org.junit.jupiter.params.provider";
import { Greeter } from "./greeter";

// A class whose tests run once for each argument, with what JUnit calls around each of these runs
@MicronautTest
@ParameterizedClass
@ValueSource({ strings: ["Ada", "Sam"] })
export class ParameterizedClassTest {
    private static ready = false;

    constructor(private readonly name: string) {
    }

    @BeforeParameterizedClassInvocation({ injectArguments: false })
    static async prepare(): Promise<void> {
        await Promise.resolve();
        ParameterizedClassTest.ready = true;
    }

    @Test
    greets(greeter: Greeter): void {
        Assertions.assertTrue(ParameterizedClassTest.ready);
        Assertions.assertEquals("Hello " + this.name, greeter.greet(this.name));
    }

    @AfterParameterizedClassInvocation({ injectArguments: false })
    static async finish(): Promise<void> {
        await Promise.resolve();
        ParameterizedClassTest.ready = false;
    }
}
