import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { Body, Consumes, Controller, Post } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";
import { Person } from "./Person";

@Requires({ property: "spec.name", value: "PersonControllerFormTest" })
//tag::class[]
@Controller("/people")
@OneObject
export class PersonController {

    inMemoryDatastore = new Map<string, Person>();
//end::class[]


//tag::formbinding[]
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Post
    save(@Body person: Person): HttpResponse<Person> {
        this.inMemoryDatastore.set(person.firstName, person);
        return HttpResponse.created(person);
    }
//end::formbinding[]

//tag::formsaveWithArgs[]
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Post("/saveWithArgs")
    saveWithArgs(firstName: string, lastName: string, age: int | null): HttpResponse<Person> {
        const p = new Person(firstName, lastName);
        if (age !== null) {
            p.age = age;
        }
        this.inMemoryDatastore.set(p.firstName, p);
        return HttpResponse.created(p);
    }
//end::formsaveWithArgs[]

//tag::formsaveWithArgsOptional[]
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Post("/saveWithArgsOptional")
    saveWithArgsOptional(firstName: string, lastName: string, age?: int): HttpResponse<Person> {
        const p = new Person(firstName, lastName);
        if (age != null) {
            p.age = age;
        }
        this.inMemoryDatastore.set(p.firstName, p);
        return HttpResponse.created(p);
    }
//end::formsaveWithArgsOptional[]

//tag::endclass[]
}
//end::endclass[]
