import { HttpStatus } from "java:io.micronaut.http";
import { Controller, Get, Header } from "java:io.micronaut.http.annotation";
import { HttpStatusException } from "java:io.micronaut.http.exceptions";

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
}
