// tag::imports[]
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { Person, PersonService } from "../reactive/PersonService";
// end::imports[]

// tag::class[]
@Controller("/executeOn/people")
export class PersonController {
    constructor(private readonly personService: PersonService) {
    }

    @Get("/{name}")
    @ExecuteOn(TaskExecutors.IO) // <1>
    byName(name: string): Person {
        return this.personService.findByName(name);
    }
}
// end::class[]
