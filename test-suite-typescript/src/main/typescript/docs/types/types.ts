import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { Book, Library } from "../books";

// tag::inferred[]
@Singleton
export class Counter {
    constructor(private readonly library: Library) {
    }

    size(): int {
        return 2;
    }

    total() { // <1>
        return this.size();
    }

    most(limit = this.total()) { // <2>
        return limit;
    }

    half() { // <3>
        return this.size() / 2;
    }
}
// end::inferred[]

// tag::accessors[]
@Singleton
export class Shelf {
    private prefix = "Shelf";

    get name(): string { // <1>
        return this.prefix;
    }

    set name(value: string) { // <2>
        this.prefix = value;
    }
}
// end::accessors[]

// tag::enum[]
export enum Size {
    SMALL = "small",
    LARGE = "large"
}

@Singleton
export class Wardrobe {
    fits(size: Size): boolean { // <1>
        return size === Size.LARGE;
    }

    all(): Size[] { // <2>
        return [Size.SMALL, Size.LARGE];
    }
}
// end::enum[]

// tag::union[]
export type Mode = "fast" | "slow" | "very-slow";

@Singleton
export class Runner {
    next(mode: Mode): Mode {
        return mode === "fast" ? "slow" : "very-slow";
    }
}
// end::union[]

@Controller("/catalogue")
export class CatalogueController {
    constructor(private readonly library: Library) {
    }

    // tag::documented[]
    /**
     * Finds a book.
     *
     * @param id The number of the book
     * @returns The book, or nothing
     */
    @Get("/{id}")
    find(id: int): Book | null {
    // end::documented[]
        return id === 1 ? this.library.find("Dune") : null;
    }
}
