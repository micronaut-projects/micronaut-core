import { HttpResponse } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import type { long } from "micronaut";
import { ShoppingCart } from "./ShoppingCart";

@Controller("/customBinding")
export class ShoppingCartController {

    // tag::method[]
    @Get("/annotated")
    checkSession(@ShoppingCart sessionId: long): HttpResponse<string> { //<1>
        return HttpResponse.ok(`Session:${sessionId}`);
    }
    // end::method[]
}
