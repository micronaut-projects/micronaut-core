import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class MyRoutesSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testCustomRoute(): Promise<void> {
        const body = await this.client.retrieve("/issues/show/12"); // <3>

        Assertions.assertNotNull(body);
        Assertions.assertEquals("Issue # 12!", body); // <4>
    }
}
