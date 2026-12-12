// tag::imports[]
import { Post } from "java:io.micronaut.http.annotation";
import { Validated } from "java:io.micronaut.validation";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import { provided } from "micronaut";
import type { int } from "micronaut";
import { Pet } from "./Pet";
// end::imports[]

// An abstract class where Java has an interface: an interface of TypeScript takes no decorator
// tag::class[]
@Validated
export abstract class PetOperations {
    // tag::save[]
    @Post
    save(@NotBlank name: string, @Min(1) age: int): Promise<Pet> {
        return provided();
    }
    // end::save[]
}
// end::class[]
