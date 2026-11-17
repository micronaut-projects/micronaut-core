import type { LocalDateTime } from "java:java.time";
import { provided } from "micronaut";
import type { int } from "micronaut";
import { Stub } from "./Stub";

// tag::class[]
@Stub
export abstract class StubExample {

    @Stub("10")
    getNumber(): int {
        return provided();
    }

    abstract getDate(): LocalDateTime | null;
}
// end::class[]
