// tag::imports[]
import { HttpStatus } from "java:io.micronaut.http";
import { ApplicationContext } from "java:io.micronaut.context";
import { Singleton } from "java:jakarta.inject";
// end::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";
import { Page } from "./page";

@Requires({ property: "spec.name", value: "JavaImportsTest" })
@Singleton
export class Statuses {
    constructor(private readonly context: ApplicationContext) {
    }

    notFound(): int {
        return HttpStatus.NOT_FOUND.getCode();
    }

    running(): boolean {
        return this.context.isRunning();
    }

    first(): Page {
        return new Page(1, 20);
    }
}
