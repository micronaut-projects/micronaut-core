// tag::class[]
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class ShoppingCart {
    sessionId: string | null = null;
    total: int | null = null;
}
// end::class[]
