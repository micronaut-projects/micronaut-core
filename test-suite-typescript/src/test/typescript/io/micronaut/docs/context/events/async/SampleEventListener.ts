// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { EventListener } from "java:io.micronaut.runtime.event.annotation";
import { Async } from "java:io.micronaut.scheduling.annotation";
import type { int } from "micronaut";
import { SampleEvent } from "../SampleEvent";
// end::imports[]
import { Singleton } from "java:jakarta.inject";

// tag::class[]
@Singleton
@OneObject
export class SampleEventListener {
    private invocationCounter = 0;

    @EventListener
    @Async
    onSampleEvent(event: SampleEvent): void {
        this.invocationCounter++;
    }

    getInvocationCounter(): int {
        return this.invocationCounter;
    }
}
// end::class[]
