import { HttpStatus, MediaType } from "java:io.micronaut.http";
import { Controller, Post, Status } from "java:io.micronaut.http.annotation";
import { Book } from "./Book";

@Controller("/amazon")
export class BookController {

    @Post({ value: "/book/{title}", consumes: [MediaType.APPLICATION_JSON, MediaType.APPLICATION_FORM_URLENCODED] })
    @Status(HttpStatus.CREATED)
    save(title: string): Book {
        return new Book(title);
    }
}
