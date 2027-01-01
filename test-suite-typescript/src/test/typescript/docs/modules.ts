// tag::types[]
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { Book, BookNotFound } from "./books"; // <1>

@Serdeable
export class SignedBook extends Book { // <2>
    constructor(title: string, pages: int, readonly signedBy: string) {
        super(title, pages);
    }
}

export class BookWithdrawn extends BookNotFound { // <3>
}

@Singleton
export class Reviews {
    longest(books: Book[]): Book { // <4>
        return books.reduce((left, right) => left.pages >= right.pages ? left : right);
    }
}
// end::types[]
