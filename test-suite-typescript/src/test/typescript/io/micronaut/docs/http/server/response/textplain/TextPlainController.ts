import { Requires } from "java:io.micronaut.context.annotation";
import { SingleResult } from "java:io.micronaut.core.async.annotation";
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import { Person } from "./Person";

@Requires({ property: "spec.name", value: "TextPlainControllerTest" })
//tag::classopening[]
@Controller("/txt")
export class TextPlainController {
//end::classopening[]

    @Get("/boolean")
    @Produces(MediaType.TEXT_PLAIN) // <1>
    bool(): string {
        return true.toString(); // <2>
    }

    @Get("/boolean/mono")
    @Produces(MediaType.TEXT_PLAIN) // <1>
    async monoBool(): Promise<string> {
        return true.toString(); // <2>
    }

    @Get("/boolean/flux")
    @Produces(MediaType.TEXT_PLAIN)
    @SingleResult
    async *fluxBool(): AsyncIterable<string> {
        yield true.toString();
    }

    @Get("/bigdecimal")
    @Produces(MediaType.TEXT_PLAIN) // <1>
    bigDecimal(): string {
        return (2n ** 63n - 1n).toString(); // <2>
    }

//tag::method[]
    @Get("/date")
    @Produces(MediaType.TEXT_PLAIN) // <1>
    date(): string {
        return new Date(2023, 7, 4).toString(); // <2>
    }
//end::method[]

    @Get("/person")
    @Produces(MediaType.TEXT_PLAIN) // <1>
    person(): string {
        return new Person("Dean Wette", 65).toString(); // <2>
    }

//tag::classclosing[]
}
//end::classclosing[]
