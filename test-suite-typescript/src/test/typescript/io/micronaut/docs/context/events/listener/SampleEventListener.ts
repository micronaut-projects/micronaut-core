// tag::imports[]
import { ShutdownEvent, StartupEvent } from "java:io.micronaut.context.event";
import { OneObject } from "java:io.micronaut.context.typescript";
import { EventListener } from "java:io.micronaut.runtime.event.annotation";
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
    onSampleEvent(event: SampleEvent): void {
        this.invocationCounter++;
    }

    @EventListener
    onStartupEvent(event: StartupEvent): void {
        // startup logic here
    }

    @EventListener
    onShutdownEvent(event: ShutdownEvent): void {
        // shutdown logic here
    }

    getInvocationCounter(): int {
        return this.invocationCounter;
    }
}
// end::class[]
