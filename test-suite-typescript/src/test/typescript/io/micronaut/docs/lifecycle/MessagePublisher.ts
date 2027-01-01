import { OneObject } from "java:io.micronaut.context.typescript";
import { ShutdownLog } from "java:io.micronaut.docs.lifecycle";
import { PreDestroy } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";

// tag::class[]
@Singleton
@OneObject
export class MessagePublisher {

    constructor() {
        ShutdownLog.add("publisher created");
    }

    @PreDestroy
    close(): void { // <3>
        ShutdownLog.add("publisher closed");
    }
}
// end::class[]
