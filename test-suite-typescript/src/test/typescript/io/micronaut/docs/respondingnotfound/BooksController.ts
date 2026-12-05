import { Requires } from "java:io.micronaut.context.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";

@Requires({ property: "spec.name", value: "respondingnotfound" })
//tag::clazz[]
@Controller("/books")
export class BooksController {
    @Get("/stock/{isbn}")
    stock(isbn: string): Record<string, unknown> | null {
        return null; //<1>
    }

    @Get("/maybestock/{isbn}")
    async maybestock(isbn: string): Promise<Record<string, unknown> | null> {
        return null; //<2>
    }
}
//end::clazz[]
