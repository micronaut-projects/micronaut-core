import { HttpRequest, HttpResponse, HttpStatus } from "java:io.micronaut.http";
import { Body, Controller, Error as OnError, Get, Post, Status } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import { Valid } from "java:jakarta.validation";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import { IllegalStateException } from "java:java.lang";
import { Stock, Tag } from "java:example.stock";
import type { int } from "micronaut";

@Serdeable
export class Book {
    constructor(@NotBlank readonly title: string, @Min(1) readonly pages: int) {
    }
}

// data that holds data, alone and in a list
@Serdeable
export class Catalog {
    constructor(readonly name: string, readonly featured: Book, readonly books: Book[]) {
    }
}

export interface Problem {
    message: string;
}

export class BookNotFound extends Error {
    constructor(readonly title: string) {
        super(`no book called ${title}`);
        this.name = "BookNotFound";
    }
}

@Singleton
export class Library {
    private readonly books = new Map<string, Book>([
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

    async findLater(title: string): Promise<Book> {
        await new Promise<void>(resolve => setTimeout(resolve, 5));
        return this.find(title);
    }

    catalog(): Catalog {
        return new Catalog("all", this.find("Emma"), [...this.books.values()]);
    }
}

@Controller("/books")
export class BookController {
    constructor(private readonly library: Library, private readonly stock: Stock) {
    }

    @Get
    catalog(): Catalog {
        return this.library.catalog();
    }

    @Get("/{title}")
    find(title: string): Book {
        return this.library.find(title);
    }

    @Get("/later/{title}")
    async later(title: string): Promise<Book> {
        return await this.library.findLater(title);
    }

    // a Java bean of the application answers, and hands out a Java object the source does not import
    @Get("/stock/{title}")
    copies(title: string): string {
        return `${this.stock.copies(title)} copies of ${this.library.find(title).title}, ${this.stock.shelf(title).describe()}`;
    }

    // a function is handed to a Java method of the JDK, on an object a Java method returned
    @Get("/shelf/{title}")
    shelf(title: string): string {
        return this.stock.find(title).map(shelf => shelf.describe()).orElse("no shelf") as string;
    }

    // a function is handed to a functional interface of the application
    @Get("/price/{title}")
    price(title: string): string {
        return `${this.stock.price(title, copies => copies * 3)}`;
    }

    // an object of a Java class is created, and a constant of the class is read
    @Get("/tag/{name}")
    tag(name: string): string {
        return this.stock.label(name === "none" ? Tag.NONE : new Tag(name));
    }

    // a future of Java is awaited
    @Get("/count/{title}")
    async count(title: string): Promise<string> {
        return `${await this.stock.copiesLater(title)} copies`;
    }

    // a Java exception is caught and asked for its message
    @Get("/reserve/{title}")
    reserve(title: string): string {
        try {
            return this.stock.reserve(title);
        } catch (e) {
            if (e instanceof IllegalStateException) {
                return `refused: ${e.getMessage()}`;
            }
            throw e;
        }
    }

    // the request is an object of the server, whose methods are those of a Java interface
    @Get("/agent")
    agent(request: HttpRequest<unknown>): string {
        return request.getHeaders().get("User-Agent") ?? "nobody";
    }

    @Post
    add(@Body @Valid book: Book): HttpResponse<Book> {
        return HttpResponse.created(book);
    }

    // a static method of Java is given a constant of an enum, and its result a method call
    @Post("/later")
    addLater(@Body book: Book): HttpResponse<Book> {
        return HttpResponse.status<Book>(HttpStatus.ACCEPTED).body(book);
    }

    @OnError(BookNotFound)
    @Status(HttpStatus.NOT_FOUND)
    notFound(error: BookNotFound): Problem {
        return { message: error.message };
    }
}
