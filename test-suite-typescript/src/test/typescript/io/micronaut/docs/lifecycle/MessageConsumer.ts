import { DependsOn } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { ShutdownLog } from "java:io.micronaut.docs.lifecycle";
import { PreDestroy } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { MessagePublisher } from "./MessagePublisher";

// tag::class[]
@Singleton
@OneObject
@DependsOn(MessagePublisher) // <1>
export class MessageConsumer {

    constructor() {
        ShutdownLog.add("consumer created");
    }

    @PreDestroy
    stop(): void { // <2>
        ShutdownLog.add("consumer stopped");
    }
}
// end::class[]
