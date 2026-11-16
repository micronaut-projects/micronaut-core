// tag::imports[]
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Person, PersonService } from "./PersonService";
// end::imports[]

// tag::class[]
@Controller("/subscribeOn/people")
export class PersonController {
    constructor(private readonly personService: PersonService) {
    }

    @Get("/{name}")
    async byName(name: string): Promise<Person> {
        return this.personService.findByName(name);
    }
}
// end::class[]
