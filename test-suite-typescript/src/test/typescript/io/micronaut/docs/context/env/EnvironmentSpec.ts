import { Property } from "java:io.micronaut.context.annotation";
import { Environment } from "java:io.micronaut.context.env";
import { Argument } from "java:io.micronaut.core.type";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

// tag::env[]
@MicronautTest({ environments: ["test", "android"] })
// end::env[]
export class EnvironmentSpec {

    @Inject
    private environment!: Environment;

    @Test
    testRunEnvironment(): void {
        // tag::env[]
        Assertions.assertTrue(this.environment.getActiveNames().contains("test"));
        Assertions.assertTrue(this.environment.getActiveNames().contains("android"));
        // end::env[]
    }
}

// The second test of the Java class starts its context with properties too, so it is a test class of its own.
// The server is not started: it would listen on the host and the port the properties name.
// tag::envProps[]
@MicronautTest({ environments: ["test", "android"], startApplication: false })
@Property({ name: "micronaut.server.host", value: "foo" })
@Property({ name: "micronaut.server.port", value: "8080" })
// end::envProps[]
export class EnvironmentPropertiesSpec {

    @Inject
    private environment!: Environment;

    @Test
    testRunEnvironmentWithProperties(): void {
        // tag::envProps[]
        Assertions.assertEquals("foo", this.environment.getProperty("micronaut.server.host", Argument.STRING).orElse("localhost"));
        // end::envProps[]
    }
}
