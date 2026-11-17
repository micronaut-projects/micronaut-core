// tag::imports[]
import { Client } from "java:io.micronaut.http.client.annotation";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import { provided } from "micronaut";
import type { int } from "micronaut";
import { Pet } from "./Pet";
import { PetOperations } from "./PetOperations";
// end::imports[]

// tag::class[]
@Client("/pets") // <1>
export class PetClient extends PetOperations { // <2>

    save(@NotBlank name: string, @Min(1) age: int): Promise<Pet> { // <3>
        return provided();
    }
}
// end::class[]
