import { Property } from "java:io.micronaut.context.annotation";
import { StringUtils } from "java:io.micronaut.core.util";
import { HttpRequest } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Named } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { SecondaryNettyServer } from "./SecondaryNettyServer";

@MicronautTest
@Property({ name: "secondary.enabled", value: StringUtils.TRUE })
@Property({ name: "micronaut.http.client.ssl.insecure-trust-all-certificates", value: StringUtils.TRUE })
export class SecondaryServerTest {
    // tag::inject[]
    @Client({ path: "/", id: SecondaryNettyServer.SERVER_ID })
    @Inject
    private httpClient!: HttpClient; // <1>

    @Named(SecondaryNettyServer.SERVER_ID)
    private embeddedServer!: EmbeddedServer; // <2>
    // end::inject[]

    @Test
    async testCallSecondaryServer(): Promise<void> {
        const result = await this.httpClient.retrieve("/test/secondary/server");
        Assertions.assertTrue(result!.endsWith(String(this.embeddedServer.getPort())));
        Assertions.assertTrue(this.embeddedServer.getScheme().toLowerCase() === "https");
    }
}

@Controller("/test/secondary/server")
export class TestController {
    @Get
    hello(request: HttpRequest<any>): string {
        return "Hello from: " + request.getServerAddress().getPort();
    }
}
