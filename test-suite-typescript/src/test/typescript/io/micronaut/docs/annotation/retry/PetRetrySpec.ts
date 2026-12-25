import { Property, Requires } from "java:io.micronaut.context.annotation";
import { Controller, Post } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { Recoverable, Retryable } from "java:io.micronaut.retry.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { IllegalStateException } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { provided } from "micronaut";
import type { int } from "micronaut";
import { Pet } from "../Pet";
import { PetOperations } from "../PetOperations";
import { PetClient } from "./PetClient";

// Java has no test of this package. As the Python suite does, this one calls the client that retries. It also calls
// a client whose server fails, which is answered by the fallback.
@Property({ name: "spec.name", value: "PetRetrySpec" })
@MicronautTest
export class PetRetrySpec {
    @Inject
    private client!: PetClient;

    @Inject
    private unavailable!: UnavailablePetClient;

    @Test
    async testRetryableClient(): Promise<void> {
        const pet = await this.client.save("Dino", 10);

        Assertions.assertEquals("Dino", pet.name);
        Assertions.assertEquals(10, pet.age);
    }

    @Test
    async testFallback(): Promise<void> {
        const pet = await this.unavailable.save("Dino", 10);

        Assertions.assertEquals("Dino", pet.name);
        Assertions.assertEquals(10, pet.age);
    }
}

@Client("/pets/unavailable")
@Retryable({ attempts: "1", delay: "10ms" })
@Recoverable({ api: PetOperations })
export class UnavailablePetClient extends PetOperations {

    save(name: string, age: int): Promise<Pet> {
        return provided();
    }
}

@Requires({ property: "spec.name", value: "PetRetrySpec" })
@Controller("/pets/unavailable")
export class UnavailablePetController {

    @Post
    save(name: string, age: int): Pet {
        throw new IllegalStateException("The pets are unavailable");
    }
}
