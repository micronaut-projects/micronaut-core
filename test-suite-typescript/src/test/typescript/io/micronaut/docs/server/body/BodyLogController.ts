// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "BodyLogFilterSpec" })
// tag::clazz[]
@Controller("/person")
export class BodyLogController {
    @Post
    create(@Body person: Person): void { // <1>
        console.info(`Creating person Person[firstName=${person.firstName}, lastName=${person.lastName}]`);
    }
}

@Introspected
export class Person {
    constructor(readonly firstName: string, readonly lastName: string) {
    }
}
// end::clazz[]
