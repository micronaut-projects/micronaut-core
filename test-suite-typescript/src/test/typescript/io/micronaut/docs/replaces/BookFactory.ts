import { Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Book } from "../requires/Book";
import { TextBook } from "./TextBook";

// tag::class[]
@Factory
export class BookFactory {

    @Singleton
    novel(): Book {
        return new Book("A Great Novel");
    }

    @Singleton
    textBook(): TextBook {
        return new TextBook("Learning 101");
    }
}
// end::class[]
