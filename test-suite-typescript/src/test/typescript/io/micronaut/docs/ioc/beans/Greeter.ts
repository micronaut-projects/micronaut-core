// tag::class[]
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inject } from "java:jakarta.inject";
import { Clock } from "java:java.time";

@Introspected({ includeInjected: true }) // <1>
export class Greeter {
    @Inject // <2>
    clock!: Clock;
}
// end::class[]
