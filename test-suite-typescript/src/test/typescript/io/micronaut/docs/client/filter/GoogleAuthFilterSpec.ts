import { Environment } from "java:io.micronaut.context.env";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest({ environments: Environment.GOOGLE_COMPUTE })
export class GoogleAuthFilterSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    // the host that gives the token is one of Google Cloud: what the filter waits for fails, and so does the request
    @Test
    async testApplyGoogleAuthFilter(): Promise<void> {
        let message = "";
        try {
            await this.client.exchange("/google-auth/api/test");
        } catch (e) {
            message = String(e);
        }
        Assertions.assertTrue(message.includes("metadata"), message);
    }
}
