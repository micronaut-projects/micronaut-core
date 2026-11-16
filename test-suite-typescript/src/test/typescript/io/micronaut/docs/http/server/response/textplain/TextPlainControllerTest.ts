import { Property } from "java:io.micronaut.context.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Person } from "./Person";

@Property({ name: "spec.name", value: "TextPlainControllerTest" })
@MicronautTest
export class TextPlainControllerTest {
    @Client("/txt")
    @Inject
    private httpClient!: HttpClient;

    @Test
    async textPlainBoolean(): Promise<void> {
        await this.asserTextResult("/boolean", "true");
    }

    @Test
    async textPlainMonoBoolean(): Promise<void> {
        await this.asserTextResult("/boolean/mono", "true");
    }

    @Test
    async textPlainFluxBoolean(): Promise<void> {
        await this.asserTextResult("/boolean/flux", "true");
    }

    @Test
    async textPlainBigDecimal(): Promise<void> {
        await this.asserTextResult("/bigdecimal", "9223372036854775807");
    }

    @Test
    async textPlainDate(): Promise<void> {
        await this.asserTextResult("/date", new Date(2023, 7, 4).toString());
    }

    @Test
    async textPlainPerson(): Promise<void> {
        await this.asserTextResult("/person", new Person("Dean Wette", 65).toString());
    }

    private async asserTextResult(url: string, expectedResult: string): Promise<void> {
        const result = await this.httpClient.retrieve(url);
        Assertions.assertEquals(expectedResult, result);
    }
}
