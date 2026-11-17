// tag::imports[]
import { PostConstruct } from "java:jakarta.annotation"; // <1>
import { Singleton } from "java:jakarta.inject";
// end::imports[]
import { IllegalStateException } from "java:java.lang";
import type { int } from "micronaut";
import { Engine } from "./Engine";

// tag::class[]
@Singleton
export class V8Engine implements Engine {

    private cylinders: int = 8;
    private initialized = false; // <2>

    start(): string {
        if (!this.initialized) {
            throw new IllegalStateException("Engine not initialized!");
        }

        return "Starting V8";
    }

    getCylinders(): int {
        return this.cylinders;
    }

    isInitialized(): boolean {
        return this.initialized;
    }

    @PostConstruct // <3>
    initialize(): void {
        this.initialized = true;
    }
}
// end::class[]
