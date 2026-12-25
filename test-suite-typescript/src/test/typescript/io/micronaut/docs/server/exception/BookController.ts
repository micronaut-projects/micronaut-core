import { Requires } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";
import { OutOfStockException } from "./OutOfStockException";

@Requires({ property: "spec.name", value: "ExceptionHandlerSpec" })
//tag::clazz[]
@Controller("/books")
export class BookController {
    @Produces(MediaType.TEXT_PLAIN)
    @Get("/stock/{isbn}")
    stock(isbn: string): int {
        throw new OutOfStockException();
    }
}
//end::clazz[]
