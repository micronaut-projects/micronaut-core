import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { RateLimitsConfiguration } from "./RateLimitsConfiguration";

// The test of EachPropertyTest that binds a list: it has properties of its own, so it is a test class of its own
@MicronautTest
@Property({ name: "ratelimits[0].period", value: "10s" })
@Property({ name: "ratelimits[0].limit", value: "1000" })
@Property({ name: "ratelimits[1].period", value: "1m" })
@Property({ name: "ratelimits[1].limit", value: "5000" })
export class EachPropertyListTest {

    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testEachPropertyList(): void {
        const beansOfType = [...this.applicationContext.getBeansOfType(RateLimitsConfiguration)];

        Assertions.assertEquals(2, beansOfType.length);
        Assertions.assertEquals(1000, beansOfType[0].limit);
        Assertions.assertEquals(5000, beansOfType[1].limit);
    }
}
