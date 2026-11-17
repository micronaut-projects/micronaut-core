import { Property, Requires } from "java:io.micronaut.context.annotation";
import { ByteBufferFactory } from "java:io.micronaut.core.io.buffer";
import { SocketUtils } from "java:io.micronaut.core.io.socket";
import { ByteBodyHttpResponse, HttpMethod, HttpRequest, MediaType } from "java:io.micronaut.http";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
import { ByteBodyFactory } from "java:io.micronaut.http.body";
import { AsyncRawHttpClient } from "java:io.micronaut.http.client";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { URI } from "java:java.net";
import { StandardCharsets } from "java:java.nio.charset";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { RawRetry } from "./RawRetry";

@MicronautTest
@Property({ name: "spec.name", value: "RawRetryTest" })
export class RawRetryTest {
    @Inject
    private server!: EmbeddedServer;

    @Inject
    private bufferFactory!: ByteBufferFactory<any, any>;

    @Test
    async theBodyGoesToTheFallbackWhenThePrimaryIsDown(): Promise<void> {
        const primary = AsyncRawHttpClient.create(URI.create("http://127.0.0.1:" + SocketUtils.findAvailableTcpPort()));
        const fallback = AsyncRawHttpClient.create(this.server.getURI());
        try {
            const factory = ByteBodyFactory.createDefault(this.bufferFactory);
            const response = await new RawRetry(primary, fallback)
                .exchange(HttpRequest.create(HttpMethod.POST, "/raw-retry/echo").contentType(MediaType.TEXT_PLAIN_TYPE), factory.copyOf("hello", StandardCharsets.UTF_8));
            Assertions.assertEquals(200, response.code());
            const raw = response as ByteBodyHttpResponse<any>;
            try {
                const bytes = await raw.byteBody().buffer();
                try {
                    Assertions.assertEquals("hello", bytes.toString(StandardCharsets.UTF_8));
                } finally {
                    bytes.close();
                }
            } finally {
                raw.close();
            }
        } finally {
            fallback.close();
            primary.close();
        }
    }
}

@Requires({ property: "spec.name", value: "RawRetryTest" })
@Controller("/raw-retry")
export class EchoController {
    @Post({ uri: "/echo", processes: "text/plain" })
    echo(@Body body: string): string {
        return body;
    }
}
