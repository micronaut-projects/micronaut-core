import { Replaces } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Book } from "../requires/Book";
import { BookService } from "./BookService";
import { JdbcBookService } from "./JdbcBookService";

// tag::class[]
@Replaces(JdbcBookService) // <1>
@Singleton
export class MockBookService implements BookService {

    readonly bookMap = new Map<string, Book>();

    findBook(title: string): Book | null {
        return this.bookMap.get(title) ?? null;
    }
}
// end::class[]
