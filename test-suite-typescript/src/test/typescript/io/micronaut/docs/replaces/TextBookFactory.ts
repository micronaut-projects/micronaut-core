import { Factory, Replaces } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { BookFactory } from "./BookFactory";
import { TextBook } from "./TextBook";

// tag::class[]
@Factory
export class TextBookFactory {

    @Singleton
    @Replaces({ value: TextBook, factory: BookFactory })
    textBook(): TextBook {
        return new TextBook("Learning 305");
    }
}
// end::class[]
