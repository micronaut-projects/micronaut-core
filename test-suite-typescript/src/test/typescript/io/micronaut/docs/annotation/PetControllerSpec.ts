import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { ConstraintViolationException } from "java:jakarta.validation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { PetClient } from "./PetClient";

@MicronautTest
export class PetControllerSpec {
    @Inject
    private client!: PetClient;

    @Test
    async testPostPet(): Promise<void> {
        // tag::post[]
        const pet = await this.client.save("Dino", 10);

        Assertions.assertEquals("Dino", pet.name);
        Assertions.assertEquals(10, pet.age);
        // end::post[]
    }

    @Test
    async testPostPetValidation(): Promise<void> {
        try {
            await this.client.save("Fred", -1);
            Assertions.fail("an age below one is refused");
        } catch (e) {
            const ex = Assertions.assertInstanceOf(ConstraintViolationException, e);
            Assertions.assertEquals("save.age: must be greater than or equal to 1", ex.getMessage());
        }
    }
}
