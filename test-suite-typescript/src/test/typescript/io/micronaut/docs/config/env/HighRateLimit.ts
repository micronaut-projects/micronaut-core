import { Duration } from "java:java.time";
import type { int } from "micronaut";
import { RateLimit } from "./RateLimit";

export class HighRateLimit extends RateLimit {

    constructor(period: Duration, limit: int) {
        super(period, limit);
    }
}
