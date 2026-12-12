import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { provided } from "micronaut";

@Client("/example/hello")
export class HelloClient {
    @Get("/{name}")
    hello(name: string): Promise<string> {
        return provided();
    }
}

@MicronautTest
export class HelloControllerTest {
    constructor(private readonly client: HelloClient) {
    }

    @Test
    async greets(): Promise<void> {
        Assertions.assertEquals("Hello Sam from TypeScript", await this.client.hello("Sam"));
    }
}
