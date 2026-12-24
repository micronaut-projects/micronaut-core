import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { Controller, Post } from "java:io.micronaut.http.annotation";
import { AsyncRequestBody } from "java:io.micronaut.http.body";
import { Person } from "./Person";
// end::imports[]

@Requires({ property: "spec.name", value: "PeopleControllerTest" })
// tag::class[]
@Controller("/people")
export class PeopleController {
    private readonly people: Person[] = [];
// end::class[]

    // tag::body[]
    @Post
    async save(body: AsyncRequestBody): Promise<HttpResponse<Person>> { // <1>
        const person = await body.body(Person); // <2>
        if (person === null) {
            return HttpResponse.badRequest();
        }
        return HttpResponse.created(await this.store(person)); // <3>
    }
    // end::body[]

    // tag::elements[]
    @Post({ uri: "/import", consumes: [MediaType.APPLICATION_JSON, MediaType.APPLICATION_JSON_STREAM] }) // <1>
    async importPeople(body: AsyncRequestBody): Promise<string> {
        let count = 0;
        const elements = body.elements(Person); // <2>
        for (let next = await elements.next(); next.isPresent(); next = await elements.next()) { // <3>
            await this.store(next.get());
            count++;
        }
        return `Imported ${count}`; // <4>
    }
    // end::elements[]

    // tag::text[]
    @Post({ uri: "/notes", consumes: MediaType.TEXT_PLAIN })
    async note(body: AsyncRequestBody): Promise<string> {
        const text = await body.text(); // <1>
        return `Received ${text.length} characters`;
    }
    // end::text[]

    // tag::store[]
    private async store(person: Person): Promise<Person> {
        this.people.push(person); // e.g. an asynchronous database call
        return person;
    }
    // end::store[]

// tag::endclass[]
}
// end::endclass[]
