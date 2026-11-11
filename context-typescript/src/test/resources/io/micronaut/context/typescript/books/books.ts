import { Singleton, Named } from "java:jakarta.inject";
import { Controller, Get, PathVariable } from "java:io.micronaut.http.annotation";
import { Duration } from "java:java.time";
import type { int } from "micronaut";

export interface Book {
    title: string;
    pages: int;
}

export interface BookRepository {
    findById(id: int): Promise<Book | null>;
}

// Module state: every context that loads this module has its own copy
let served = 0;

export function servedCount(): int {
    return served;
}

@Singleton
export class BookService {
    constructor(private readonly books: BookRepository, @Named("audit") private readonly audit: string[]) {}

    find(id: int): Promise<Book | null> {
        return this.books.findById(id);
    }

    async title(id: int): Promise<string> {
        const book = await this.books.findById(id);
        this.audit.push(`title ${id}`);
        return book ? book.title.toUpperCase() : "none";
    }

    async slowTitle(id: int, delay: Duration): Promise<string> {
        await new Promise(resolve => setTimeout(resolve, delay.toMillis()));
        return this.title(id);
    }
}

@Controller("/books")
export class BookController {
    constructor(private readonly service: BookService) {}

    @Get("/{id}")
    show(@PathVariable id: int): Promise<Book | null> {
        served++;
        return this.service.find(id);
    }

    @Get("/{id}/title")
    title(@PathVariable id: int): Promise<string> {
        served++;
        return this.service.title(id);
    }
}
