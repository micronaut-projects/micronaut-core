import { Requires } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";

@Requires({ property: "spec.name", value: "TaskExecutorsBlockingTest" })
//tag::clazz[]
@Controller("/hello")
export class HelloWorldController {

    @ExecuteOn(TaskExecutors.BLOCKING)
    @Produces(MediaType.TEXT_PLAIN)
    @Get("/world")
    index(): string {
        return "Hello World";
    }
}
//end::clazz[]
