// tag::imports[]
import { Controller, Get, PathVariable } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";
// end::imports[]

// tag::startclass[]
@Controller("/issues") // <1>
export class IssuesController {
// end::startclass[]

    // tag::normal[]
    @Get("/{number}") // <2>
    issue(number: int): string { // <3>
        return `Issue # ${number}!`; // <4>
    }

    @Get("/issue/{number}")
    issueFromId(@PathVariable("number") id: int): string { // <5>
        return `Issue # ${id}!`;
    }
    // end::normal[]

    // tag::defaultvalue[]
    @Get("/default{/number}") // <1>
    issueFromIdOrDefault(@PathVariable({ defaultValue: "0" }) number: int): string { // <2>
        return `Issue # ${number}!`;
    }
    // end::defaultvalue[]

// tag::endclass[]
}
// end::endclass[]
