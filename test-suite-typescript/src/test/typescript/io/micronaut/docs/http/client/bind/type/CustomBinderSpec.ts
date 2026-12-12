import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Metadata } from "./Metadata";
import { MetadataClient } from "./MetadataClient";

@MicronautTest
export class CustomBinderSpec {
    @Inject
    private client!: MetadataClient;

    @Test
    async testBindingToTheRequest(): Promise<void> {
        const resp = await this.client.get(new Metadata(3.6, 42));
        Assertions.assertEquals("3.6", resp);
    }
}
