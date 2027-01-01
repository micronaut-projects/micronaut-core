import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Closing } from "./extending";

// A class that extends a Java class overrides its methods, reaches them with super and calls the ones it inherits.
@MicronautTest
export class ExtendingTest {
    @Inject
    private closing!: Closing;

    @Test
    theJavaMethodCallsWhatTheClassOverrides(): void {
        Assertions.assertEquals("NOTICE FOR TODAY: we close at five", this.closing.text());
        Assertions.assertEquals("Attention. NOTICE FOR TODAY: we close at five", this.closing.announce());
    }
}
