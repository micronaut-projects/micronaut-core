import { Property, Requires } from "java:io.micronaut.context.annotation";
import { Controller, Get, Header } from "java:io.micronaut.http.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { HelloClient } from "./HelloClient";

@Property({ name: "spec.name", value: "VersionedHelloClientSpec" })
@MicronautTest
export class HelloClientSpec {
    @Inject
    private client!: HelloClient;

    @Test
    async testTheVersionIsSentInAHeader(): Promise<void> {
        Assertions.assertEquals("Hello Fred from version 1", await this.client.sayHello("Fred"));
        Assertions.assertEquals("Hello Fred from version 2", await this.client.sayHelloTwo("Fred"));
    }
}

@Requires({ property: "spec.name", value: "VersionedHelloClientSpec" })
@Controller("/hello")
export class VersionedHelloController {
    @Get("/greeting/{name}")
    greeting(name: string, @Header("X-API-VERSION") version: string): string {
        return `Hello ${name} from version ${version}`;
    }
}
