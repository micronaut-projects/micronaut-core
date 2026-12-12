import { Property, Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { MdcService } from "./MdcService";

@Controller("/mdc")
@Requires({ property: "mdc.example.service.enabled" })
export class MDCController {

    constructor(private readonly mdcService: MdcService) {
    }

    @Get({ value: "/test", produces: MediaType.TEXT_PLAIN })
    test(): string {
        return this.mdcService.createUser("Denis");
    }
}

@Property({ name: "mdc.example.service.enabled", value: "true" })
@MicronautTest
export class MdcServiceSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testFilterSpec(): Promise<void> {
        const response = String(await this.client.retrieve(HttpRequest.GET("/mdc/test")));
        Assertions.assertTrue(response.startsWith("New user id: "), response);
        Assertions.assertTrue(response.endsWith(" name: Denis"), response);
    }
}
