import { Fallback } from "java:io.micronaut.retry.annotation";
import type { int } from "micronaut";
import { Pet } from "../Pet";
import { PetOperations } from "../PetOperations";

// tag::class[]
@Fallback
export class PetFallback extends PetOperations {
    async save(name: string, age: int): Promise<Pet> {
        const pet = new Pet(name, age);
        return pet;
    }
}
// end::class[]
