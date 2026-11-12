import { Value } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Greeter } from "./greeter";

// A method Micronaut injects runs before the fields of a class that extends its class are set, as it does in Java.
// The object of the test exists from then on, and is given the fields when they are injected.
export abstract class Prepared {
    protected early = "nothing";

    @Inject
    prepare(greeter: Greeter): void {
        this.early = greeter.greet("early");
    }
}

@MicronautTest
export class InjectionOrderTest extends Prepared {
    @Inject
    private greeter!: Greeter;

    @Value("${order.note:noted}")
    private note!: string;

    @Test
    hasTheFieldsOfTheSubclass(): void {
        Assertions.assertEquals("Hello early", this.early);
        Assertions.assertEquals("Hello Sam", this.greeter.greet("Sam"));
        Assertions.assertEquals("noted", this.note);
    }
}
