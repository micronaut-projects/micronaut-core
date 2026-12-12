// tag::imports[]
import { Controller, Error as OnError, Get, Status } from "java:io.micronaut.http.annotation";
import { HttpStatus } from "java:io.micronaut.http";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
// end::imports[]

// tag::data[]
@Serdeable // <1>
export class Book {
    constructor(readonly title: string, readonly pages: int) { // <2>
    }

    label(): string { // <3>
        return `${this.title} (${this.pages})`;
    }
}
// end::data[]

// tag::shape[]
export interface Shelf { // <1>
    name: string;
    books: Book[];
}
// end::shape[]

export interface Problem {
    message: string;
}

// tag::error[]
export class BookNotFound extends Error { // <1>
    constructor(readonly title: string) {
        super(`no book called ${title}`);
        this.name = "BookNotFound";
    }
}
// end::error[]

// tag::bean[]
@Singleton
export class Library {
    private readonly books = new Map<string, Book>([ // <1>
        ["Dune", new Book("Dune", 412)],
        ["Emma", new Book("Emma", 474)]
    ]);

    find(title: string): Book {
        const book = this.books.get(title);
        if (book === undefined) {
            throw new BookNotFound(title);
        }
        return book;
    }

    shelf(name: string): Shelf {
        return { name, books: [...this.books.values()] }; // <2>
    }

    async findLater(title: string): Promise<Book> { // <3>
        await Promise.resolve();
        return this.find(title);
    }
}
// end::bean[]

// tag::controller[]
@Controller("/books")
export class BookController {
    constructor(private readonly library: Library) { // <1>
    }

    @Get("/{title}")
    find(title: string): Book { // <2>
        return this.library.find(title);
    }

    @Get("/shelves/{name}")
    shelf(name: string): Shelf {
        return this.library.shelf(name);
    }

    @OnError(BookNotFound) // <3>
    @Status(HttpStatus.NOT_FOUND)
    notFound(error: BookNotFound): Problem {
        return { message: error.message };
    }
}
// end::controller[]
