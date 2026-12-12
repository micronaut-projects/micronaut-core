import { Requires } from "java:io.micronaut.context.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { Thread } from "java:java.lang";
import type { int } from "micronaut";

// A route that blocks runs in a worker context, on a thread of the executor it names. One that does not is
// answered by the event loop its request arrived on.
@Requires({ property: "spec.name", value: "SlowControllerTest" })
@Controller("/slow")
export class SlowController {
    private calls: int = 0;

    @Get("/blocking/{millis}")
    @ExecuteOn(TaskExecutors.BLOCKING)
    blocking(millis: int): string {
        Thread.sleep(millis);
        return Thread.currentThread().getName();
    }

    @Get("/later")
    @ExecuteOn(TaskExecutors.BLOCKING)
    async later(): Promise<string> {
        const before = Thread.currentThread().getName();
        await new Promise<void>((resolve) => setTimeout(resolve, 10));
        return before + "|" + Thread.currentThread().getName();
    }

    @Get("/quick")
    quick(): string {
        return Thread.currentThread().getName();
    }

    // the object of a worker is another than the object of an event loop
    @Get("/counted")
    @ExecuteOn(TaskExecutors.BLOCKING)
    counted(): int {
        return ++this.calls;
    }
}
