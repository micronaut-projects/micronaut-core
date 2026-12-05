import { Get, Header } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
import type { int } from "micronaut";
import { Pet } from "../Pet";
import { PetOperations } from "../PetOperations";

// tag::class[]
@Client("/pets")
@Header({ name: "X-Pet-Client", value: "${pet.client.id}" })
export class PetClient extends PetOperations {

    save(name: string, age: int): Promise<Pet> {
        return provided();
    }

    @Get("/{name}")
    get(name: string): Promise<Pet> {
        return provided();
    }
}
// end::class[]
