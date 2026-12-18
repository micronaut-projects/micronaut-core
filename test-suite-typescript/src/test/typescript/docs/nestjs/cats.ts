// tag::imports[]
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { HttpRequest, HttpResponse, HttpStatus } from "java:io.micronaut.http";
import { Body, Controller, Error as OnError, Get, Post, RequestFilter, ServerFilter, Status } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Validated } from "java:io.micronaut.validation";
import { PostConstruct } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { Valid } from "java:jakarta.validation";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";
// end::imports[]

// tag::data[]
@Serdeable
export class CreateCat { // <1>
    @NotBlank // <2>
    name: string = "";

    @Min(0)
    age: int = 0; // <3>

    breed: string = "";
}

export interface Cat { // <4>
    id: int;
    name: string;
    age: int;
    breed: string;
}
// end::data[]

// tag::configuration[]
@ConfigurationProperties("cats") // <1>
export class CatsConfiguration {
    limit: int = 3; // <2>
}
// end::configuration[]

// tag::error[]
export class TooManyCats extends Error {
    constructor(limit: int) {
        super(`There is room for ${limit} cats`);
        this.name = "TooManyCats";
    }
}
// end::error[]

// tag::service[]
@Singleton // <1>
@OneObject // <2>
export class CatsService {
    private readonly cats: Cat[] = [];

    constructor(private readonly configuration: CatsConfiguration) { // <3>
    }

    @PostConstruct // <4>
    open(): void {
        this.cats.push({ id: 1, name: "Tom", age: 3, breed: "tabby" });
    }

    create(cat: CreateCat): Cat {
        if (this.cats.length >= this.configuration.limit) {
            throw new TooManyCats(this.configuration.limit);
        }
        const created: Cat = { id: this.cats.length + 1, name: cat.name, age: cat.age, breed: cat.breed };
        this.cats.push(created);
        return created;
    }

    findAll(): Cat[] {
        return [...this.cats];
    }

    findOne(id: int): Cat | null {
        return this.cats.find(cat => cat.id === id) ?? null;
    }
}
// end::service[]

export interface Problem {
    message: string;
}

// tag::controller[]
@Validated // <1>
@Controller("/cats")
export class CatsController {
    constructor(private readonly cats: CatsService) { // <2>
    }

    @Post
    @Status(HttpStatus.CREATED)
    create(@Body @Valid cat: CreateCat): Cat { // <3>
        return this.cats.create(cat);
    }

    @Get
    findAll(): Cat[] {
        return this.cats.findAll();
    }

    @Get("/{id}") // <4>
    findOne(id: int): Cat | null { // <5>
        return this.cats.findOne(id);
    }

    @OnError(TooManyCats) // <6>
    @Status(HttpStatus.CONFLICT)
    full(error: TooManyCats): Problem {
        return { message: error.message };
    }
}
// end::controller[]

// tag::filter[]
@ServerFilter("/cats/**") // <1>
export class KeyFilter {
    @RequestFilter
    check(request: HttpRequest<unknown>): HttpResponse<unknown> | null { // <2>
        if (request.getMethodName() === "GET" || request.getHeaders().get("x-key") === "secret") {
            return null; // <3>
        }
        return HttpResponse.status(HttpStatus.FORBIDDEN);
    }
}
// end::filter[]
