import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { PetClient } from "./PetClient";

@Property({ name: "pet.client.id", value: "11" })
@MicronautTest
export class HeaderSpec {
    @Inject
    private client!: PetClient;

    @Test
    async testSenderHeaders(): Promise<void> {
        const pet = await this.client.get("Fred");

        Assertions.assertNotNull(pet);

        Assertions.assertEquals(11, pet.age);
    }
}
