import { Factory, Replaces } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Book } from "../requires/Book";
import { BookFactory } from "./BookFactory";

// tag::class[]
@Factory
@Replaces({ factory: BookFactory })
export class CustomBookFactory {

    @Singleton
    otherNovel(): Book {
        return new Book("An OK Novel");
    }
}
// end::class[]
