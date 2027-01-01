import { Duration } from "java:java.time";
import type { int } from "micronaut";

export class RateLimit {
    private readonly period: Duration;
    private readonly limit: int;

    constructor(period: Duration, limit: int) {
        this.period = period;
        this.limit = limit;
    }

    getPeriod(): Duration {
        return this.period;
    }

    getLimit(): int {
        return this.limit;
    }
}
