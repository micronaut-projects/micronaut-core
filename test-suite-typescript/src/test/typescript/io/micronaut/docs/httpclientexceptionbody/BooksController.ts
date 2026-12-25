import { Replaces, Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse, HttpStatus } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { BookController } from "../../../../docs/books";
import { Book } from "./Book";

// the application of this suite serves GET /books/{title} itself, which would match the same requests
@Replaces(BookController)
@Requires({ property: "spec.name", value: "BindHttpClientExceptionBodySpec" })
//tag::clazz[]
@Controller("/books")
export class BooksController {

    @Get("/{isbn}")
    find(isbn: string): HttpResponse<any> {
        if (isbn === "1680502395") {
            const m = new Map<string, unknown>();
            m.set("status", 401);
            m.set("error", "Unauthorized");
            m.set("message", "No message available");
            m.set("path", "/books/" + isbn);
            return HttpResponse.status(HttpStatus.UNAUTHORIZED).body(m);
        }

        return HttpResponse.ok(new Book("1491950358", "Building Microservices"));
    }
}
//end::clazz[]
