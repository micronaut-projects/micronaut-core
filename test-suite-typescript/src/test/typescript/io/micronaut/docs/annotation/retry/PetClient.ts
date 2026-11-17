import { Client } from "java:io.micronaut.http.client.annotation";
import { Retryable } from "java:io.micronaut.retry.annotation";
import { provided } from "micronaut";
import type { int } from "micronaut";
import { Pet } from "../Pet";
import { PetOperations } from "../PetOperations";

// tag::class[]
@Client("/pets")
@Retryable()
export class PetClient extends PetOperations {

    save(name: string, age: int): Promise<Pet> {
        return provided();
    }
}
// end::class[]
