import { Requires } from "java:io.micronaut.context.annotation";
import { Retryable } from "java:io.micronaut.retry.annotation";
import { Singleton } from "java:jakarta.inject";
import { Book } from "./Book";

// Java's methods fail four times before they answer, which they count in a field of the bean. A bean written in
// TypeScript has a field for each event loop, so the methods here answer at once.
@Singleton
@Requires({ property: "spec.name", value: "NamedRetrySpec" })
export class NamedRetryBookService {

    // tag::named[]
    @Retryable({ name: "books" }) // <1>
    findBook(title: string): Book {
        // ...
    // end::named[]
        return new Book(title);
    }

    // tag::override[]
    @Retryable({ name: "books", attempts: "1" }) // <1>
    getBook(title: string): Book {
        // ...
    // end::override[]
        return new Book(title);
    }
}
