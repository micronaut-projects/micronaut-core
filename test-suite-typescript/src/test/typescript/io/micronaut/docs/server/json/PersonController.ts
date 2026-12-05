import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { HttpRequest, HttpResponse, HttpStatus } from "java:io.micronaut.http";
import { Body, Controller, Error, Get, Post } from "java:io.micronaut.http.annotation";
import { JsonError, Link } from "java:io.micronaut.http.hateoas";
import { JsonSyntaxException } from "java:io.micronaut.json";
import { RuntimeException, Throwable } from "java:java.lang";
import type { int } from "micronaut";
import { Person } from "./Person";

@Requires({ property: "spec.name", value: "PersonControllerSpec" })
// tag::class[]
@Controller("/people")
@OneObject
export class PersonController {

    private readonly inMemoryDatastore = new Map<string, Person>();
// end::class[]

    @Get
    index(): Person[] {
        return [...this.inMemoryDatastore.values()];
    }

    @Get("/{name}")
    async get(name: string): Promise<Person | null> {
        return this.inMemoryDatastore.get(name) ?? null;
    }

    // tag::single[]
    @Post("/saveReactive")
    async saveReactive(@Body person: AsyncIterable<Person>): Promise<HttpResponse<Person>> { // <1>
        for await (const p of person) {
            this.inMemoryDatastore.set(p.firstName, p); // <2>
            return HttpResponse.created(p); // <3>
        }
        return HttpResponse.notFound();
    }
    // end::single[]

    // tag::args[]
    @Post("/saveWithArgs")
    saveWithArgs(firstName: string, lastName: string, age: int | null): HttpResponse<Person> {
        const p = new Person(firstName, lastName);
        if (age !== null) {
            p.age = age;
        }
        this.inMemoryDatastore.set(p.firstName, p);
        return HttpResponse.created(p);
    }
    // end::args[]

    // tag::future[]
    @Post("/saveFuture")
    async saveFuture(@Body person: Promise<Person>): Promise<HttpResponse<Person>> {
        const p = await person;
        this.inMemoryDatastore.set(p.firstName, p);
        return HttpResponse.created(p);
    }
    // end::future[]

    // tag::regular[]
    @Post
    save(@Body person: Person): HttpResponse<Person> {
        this.inMemoryDatastore.set(person.firstName, person);
        return HttpResponse.created(person);
    }
    // end::regular[]

    @Get("/error")
    throwError(): string {
        throw new RuntimeException("Something went wrong");
    }

    // tag::localError[]
    @Error
    jsonError(request: HttpRequest<unknown>, e: JsonSyntaxException): HttpResponse<JsonError> { // <1>
        const error = new JsonError("Invalid JSON: " + e.getMessage()) // <2>
            .link(Link.SELF, Link.of(request.getUri()));

        return HttpResponse.status<JsonError>(HttpStatus.BAD_REQUEST, "Fix Your JSON")
            .body(error); // <3>
    }
    // end::localError[]

    // tag::globalError[]
    @Error({ global: true }) // <1>
    error(request: HttpRequest<unknown>, e: Throwable): HttpResponse<JsonError> {
        const error = new JsonError("Bad Things Happened: " + e.getMessage()) // <2>
            .link(Link.SELF, Link.of(request.getUri()));

        return HttpResponse.serverError<JsonError>()
            .body(error); // <3>
    }
    // end::globalError[]

    // tag::statusError[]
    @Error({ status: HttpStatus.NOT_FOUND })
    notFound(request: HttpRequest<unknown>): HttpResponse<JsonError> { // <1>
        const error = new JsonError("Person Not Found") // <2>
            .link(Link.SELF, Link.of(request.getUri()));

        return HttpResponse.notFound<JsonError>()
            .body(error); // <3>
    }
    // end::statusError[]

// tag::endclass[]
}
// end::endclass[]
