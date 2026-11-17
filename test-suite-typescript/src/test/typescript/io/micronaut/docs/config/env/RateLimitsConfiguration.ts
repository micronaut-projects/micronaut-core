// tag::clazz[]
import { EachProperty, Parameter } from "java:io.micronaut.context.annotation";
import { Ordered } from "java:io.micronaut.core.order";
import { Duration } from "java:java.time";
import type { int } from "micronaut";

@EachProperty({ value: "ratelimits", list: true }) // <1>
export class RateLimitsConfiguration implements Ordered { // <2>

    period: Duration | null = null;
    limit: int | null = null;

    constructor(@Parameter private readonly index: int) { // <3>
    }

    getOrder(): int {
        return this.index;
    }
}
// end::clazz[]
