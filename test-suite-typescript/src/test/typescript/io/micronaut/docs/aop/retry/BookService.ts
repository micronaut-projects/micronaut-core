import { CircuitBreaker, Retryable } from "java:io.micronaut.retry.annotation";
import { Book } from "./Book";

export class BookService {

    // tag::simple[]
    @Retryable
    listBooks(): Book[] {
        // ...
    // end::simple[]
        return [new Book("The Stand")];
    }

    // tag::circuit[]
    @CircuitBreaker({ reset: "30s" })
    findBooks(): Book[] {
        // ...
    // end::circuit[]
        return [new Book("The Stand")];
    }

    // tag::attempts[]
    @Retryable({ attempts: "5",
                 delay: "2s" })
    findBook(title: string): Book {
        // ...
    // end::attempts[]
        return new Book(title);
    }

    // tag::config[]
    @Retryable({ attempts: "${book.retry.attempts:3}",
                 delay: "${book.retry.delay:1s}" })
    getBook(title: string): Book {
        // ...
    // end::config[]
        return new Book(title);
    }

    // tag::reactive[]
    @Retryable
    async *streamBooks(): AsyncIterable<Book> {
        // ...
    // end::reactive[]
        yield new Book("The Stand");
    }
}
