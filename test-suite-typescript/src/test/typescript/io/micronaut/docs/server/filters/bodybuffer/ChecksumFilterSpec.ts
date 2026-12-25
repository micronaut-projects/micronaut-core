import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { MessageDigest } from "java:java.security";
import { HexFormat } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "ChecksumFilterSpec" })
@MicronautTest
export class ChecksumFilterSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theFilterReadsTheBodyAndTheControllerReadsItAgain(): Promise<void> {
        const body = "x".repeat(256 * 1024);
        const response = await this.client.retrieve(HttpRequest.POST("/checksum", body)
            .contentType(MediaType.TEXT_PLAIN_TYPE)
            .header("X-Content-SHA256", sha256(body)));
        Assertions.assertEquals(`Received ${body.length} characters`, response);
    }

    @Test
    async aMismatchIsRejected(): Promise<void> {
        try {
            await this.client.retrieve(HttpRequest.POST("/checksum", "hello")
                .contentType(MediaType.TEXT_PLAIN_TYPE)
                .header("X-Content-SHA256", "wrong"));
            Assertions.fail("the checksum does not match");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(HttpStatus.BAD_REQUEST, (e as HttpClientResponseException).getStatus());
        }
    }
}

function sha256(text: string): string {
    const bytes = Array.from(text, (character) => character.charCodeAt(0));
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
}
