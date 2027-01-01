import { CircuitBreakerOperations, CircuitBreakerOperationsFactory, CircuitBreakerPolicy, RetryOperations, RetryOperationsFactory, RetryPolicy } from "java:io.micronaut.retry";
import { Singleton } from "java:jakarta.inject";
import { IllegalStateException } from "java:java.lang";
import { Duration } from "java:java.time";
import { CompletableFuture } from "java:java.util.concurrent";
import { Book } from "./Book";

// Java counts the attempts in fields of the bean, which a test resets. Here each call counts its own attempts, in
// a variable the function closes over: a field of a bean written in TypeScript exists once for each event loop.
@Singleton
export class ProgrammaticBookService {

    private readonly retryOperations: RetryOperations;
    private readonly circuitBreakerOperations: CircuitBreakerOperations;

    constructor(retryOperationsFactory: RetryOperationsFactory,
                circuitBreakerOperationsFactory: CircuitBreakerOperationsFactory) {
        // tag::programmatic-policy[]
        const retryPolicy = RetryPolicy.builder()
            .maxAttempts(5)
            .delay(Duration.ofMillis(5))
            .build();
        const circuitBreakerPolicy = CircuitBreakerPolicy.builder()
            .maxAttempts(3)
            .delay(Duration.ofMillis(5))
            .resetTimeout(Duration.ofMillis(100))
            .build();
        // end::programmatic-policy[]
        this.retryOperations = retryOperationsFactory.createRetryOperations(retryPolicy);
        this.circuitBreakerOperations = circuitBreakerOperationsFactory.createCircuitBreakerOperations(circuitBreakerPolicy);
    }

    // tag::programmatic-sync[]
    listBooks(): Book[] {
        let attempts = 0;
        return this.retryOperations.execute(() => {
            if (++attempts < 3) {
                throw new IllegalStateException("Temporary failure");
            }
            return [new Book("The Stand")];
        });
    }
    // end::programmatic-sync[]

    // tag::programmatic-async[]
    async findBook(title: string): Promise<Book> {
        let attempts = 0;
        return this.retryOperations.executeCompletionStage(() => CompletableFuture.supplyAsync(() => {
            if (++attempts < 3) {
                throw new IllegalStateException("Temporary failure");
            }
            return new Book(title);
        }));
    }
    // end::programmatic-async[]

    // tag::programmatic-reactive[]
    streamBooks(): AsyncIterable<Book> {
        let attempts = 0;
        return this.retryOperations.executePublisher(() => this.attemptStream(++attempts));
    }

    private async *attemptStream(attempt: number): AsyncIterable<Book> {
        if (attempt < 3) {
            throw new IllegalStateException("Temporary failure");
        }
        yield new Book("The Stand");
    }
    // end::programmatic-reactive[]

    // tag::programmatic-circuit[]
    findBookWithCircuitBreaker(title: string): Book {
        let attempts = 0;
        return this.circuitBreakerOperations.execute(() => {
            if (++attempts < 4) {
                throw new IllegalStateException("Circuit failure");
            }
            return new Book(title);
        });
    }
    // end::programmatic-circuit[]
}
