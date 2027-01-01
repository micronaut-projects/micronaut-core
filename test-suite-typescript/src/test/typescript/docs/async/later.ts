import { Requires } from "java:io.micronaut.context.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Singleton } from "java:jakarta.inject";

@Requires({ property: "spec.name", value: "AsyncTest" })
@Singleton
export class Greetings {
    async find(name: string): Promise<string> {
        await Promise.resolve();
        return "hello " + name;
    }
}

@Requires({ property: "spec.name", value: "AsyncTest" })
@Controller("/greetings")
export class GreetingController {
    constructor(private readonly greetings: Greetings) {
    }

    // tag::later[]
    @Get("/later/{name}")
    async later(name: string): Promise<string> {
        const greeting = await this.greetings.find(name);
        return greeting.toUpperCase();
    }
    // end::later[]
}
