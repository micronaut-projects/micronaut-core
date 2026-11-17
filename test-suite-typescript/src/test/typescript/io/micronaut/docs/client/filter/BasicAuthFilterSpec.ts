import { Property, Requires } from "java:io.micronaut.context.annotation";
import { BasicAuth } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { BasicAuthClient } from "./BasicAuthClient";

@Property({ name: "spec.name", value: "BasicAuthFilterSpec" })
@MicronautTest
export class BasicAuthFilterSpec {
    @Inject
    private client!: BasicAuthClient;

    @Test
    async testTheFilterIsApplied(): Promise<void> {
        Assertions.assertEquals("user:pass", await this.client.getMessage());
    }
}

@Requires({ property: "spec.name", value: "BasicAuthFilterSpec" })
@Controller("/message")
export class BasicAuthController {

    @Get
    message(basicAuth: BasicAuth): string {
        return basicAuth.getUsername() + ":" + basicAuth.getPassword();
    }
}
