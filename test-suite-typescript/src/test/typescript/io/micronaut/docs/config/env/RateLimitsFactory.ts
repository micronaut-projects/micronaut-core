// tag::clazz[]
import { Factory } from "java:io.micronaut.context.annotation";
import { Order } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Duration } from "java:java.time";
import { HighRateLimit } from "./HighRateLimit";
import { LowRateLimit } from "./LowRateLimit";

@Factory
export class RateLimitsFactory {

    @Singleton
    @Order(20)
    rateLimit2(): LowRateLimit {
        return new LowRateLimit(Duration.ofMinutes(50), 100);
    }

    @Singleton
    @Order(10)
    rateLimit1(): HighRateLimit {
        return new HighRateLimit(Duration.ofMinutes(50), 1000);
    }
}
// end::clazz[]
