import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { RateLimit } from "./RateLimit";

@MicronautTest
export class OrderTest {

    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testOrderOnFactories(): void {
        const rateLimits = this.applicationContext.streamOfType(RateLimit)
                .toList();

        Assertions.assertEquals(
                2,
                rateLimits.size()
        );
        Assertions.assertEquals(1000, rateLimits.get(0).getLimit());
        Assertions.assertEquals(100, rateLimits.get(1).getLimit());
    }
}
