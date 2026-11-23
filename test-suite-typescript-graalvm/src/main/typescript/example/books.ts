import { HttpRequest, HttpResponse, HttpStatus } from "java:io.micronaut.http";
import { Body, Controller, Error as OnError, Get, Post, Status } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import { Valid } from "java:jakarta.validation";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import { Stock } from "java:example.stock";
import type { int } from "micronaut";

@Serdeable
export class Book {
    constructor(@NotBlank readonly title: string, @Min(1) readonly pages: int) {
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
}

@Controller("/books")
export class BookController {
    constructor(private readonly library: Library, private readonly stock: Stock) {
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

    // the request is an object of the server, whose methods are those of a Java interface
    @Get("/agent")
    agent(request: HttpRequest<unknown>): string {
        return request.getHeaders().get("User-Agent") ?? "nobody";
    }

    @Post
    add(@Body @Valid book: Book): HttpResponse<Book> {
        return HttpResponse.created(book);
    }

    @OnError(BookNotFound)
    @Status(HttpStatus.NOT_FOUND)
    notFound(error: BookNotFound): Problem {
        return { message: error.message };
    }
}
