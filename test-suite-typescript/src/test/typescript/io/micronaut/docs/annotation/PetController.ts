// tag::imports[]
import { Controller } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";
import { Pet } from "./Pet";
import { PetOperations } from "./PetOperations";
// end::imports[]

// tag::class[]
@Controller("/pets")
export class PetController extends PetOperations {

    async save(name: string, age: int): Promise<Pet> {
        const pet = new Pet(name, age);
        // save to database or something
        return pet;
    }
}
// end::class[]
