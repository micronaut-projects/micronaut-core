import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { HttpStatus } from "java:io.micronaut.http";
import { Controller, Get, Header } from "java:io.micronaut.http.annotation";
import { HttpStatusException } from "java:io.micronaut.http.exceptions";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

// A data class with a property that JSON names otherwise than the class does
@Serdeable
export class Profile {
    constructor(@JsonProperty("display_name") readonly displayName: string, readonly visits: int) {
    }

    // an accessor is written as JSON where it says how JSON names it
    @JsonProperty("first_name")
    get firstName(): string {
        return this.displayName.split(" ")[0];
    }
}

// A route that asks who is calling. It stands in for a secured route: it reads a token from a header and answers
// 401 without the right one.
@Controller("/account")
export class AccountController {
    @Get("/name")
    name(@Header("Authorization") authorization: string | null): string {
        if (authorization !== "Bearer renewed") {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "sign in first");
        }
        return "Sam";
    }

    @Get("/profile")
    profile(): Profile {
        return new Profile("Sam of Arrakis", 3);
    }
}
