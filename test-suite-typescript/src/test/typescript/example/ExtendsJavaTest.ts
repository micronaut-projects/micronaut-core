import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { JavaBaseTest } from "java:example";
import { Greeter } from "./greeter";

@MicronautTest
export class ExtendsJavaTest extends JavaBaseTest {
    constructor(private readonly greeter: Greeter) {
        super();
    }

    protected suffix(): string {
        return this.greeter.greet("Sam");
    }

    @Test
    callsWhatTheJavaClassHas(): void {
        Assertions.assertEquals("HI Hello Sam", this.shout("hi"));
    }
}
