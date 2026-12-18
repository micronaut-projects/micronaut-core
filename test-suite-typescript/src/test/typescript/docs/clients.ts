// tag::client[]
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
import { Book, Shelf } from "./books";

@Client("/books")
export class BookClient {
    @Get("/{title}")
    find(title: string): Promise<Book | null> { // <1>
        return provided(); // <2>
    }

    @Get("/shelves/{name}")
    shelf(name: string): Promise<Shelf> {
        return provided();
    }
}
// end::client[]

// tag::abstractClient[]
@Client("/books")
export abstract class StrictBookClient {
    // @ts-expect-error: TypeScript takes no decorator on an abstract method
    @Get("/{title}")
    abstract find(title: string): Promise<Book | null>;
}
// end::abstractClient[]
