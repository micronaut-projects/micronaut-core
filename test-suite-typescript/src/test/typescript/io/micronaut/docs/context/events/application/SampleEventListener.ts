// tag::imports[]
import { ApplicationEventListener } from "java:io.micronaut.context.event";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { SampleEvent } from "../SampleEvent";
// end::imports[]

// tag::class[]
@Singleton
@OneObject
export class SampleEventListener implements ApplicationEventListener.Required<SampleEvent> {
    private invocationCounter = 0;

    onApplicationEvent(event: SampleEvent): void {
        this.invocationCounter++;
    }

    getInvocationCounter(): int {
        return this.invocationCounter;
    }
}
// end::class[]
