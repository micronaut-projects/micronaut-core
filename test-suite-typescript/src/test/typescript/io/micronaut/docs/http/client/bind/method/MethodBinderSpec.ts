import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { NameAuthorizedClient } from "./NameAuthorizedClient";

@MicronautTest
export class MethodBinderSpec {
    @Inject
    private client!: NameAuthorizedClient;

    @Test
    async testBindingToTheRequest(): Promise<void> {
        const resp = await this.client.get();
        Assertions.assertEquals("Hello, Bob", resp);
    }
}
