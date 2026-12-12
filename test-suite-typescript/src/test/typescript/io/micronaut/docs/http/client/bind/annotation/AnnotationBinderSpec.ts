import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { MetadataClient } from "./MetadataClient";

@MicronautTest
export class AnnotationBinderSpec {
    @Inject
    private client!: MetadataClient;

    @Test
    async testBindingToTheRequest(): Promise<void> {
        const metadata = new Map<string, any>();
        metadata.set("version", 3.6);
        metadata.set("deploymentId", 42);
        const resp = await this.client.get(metadata);
        Assertions.assertEquals("3.6", resp);
    }
}
