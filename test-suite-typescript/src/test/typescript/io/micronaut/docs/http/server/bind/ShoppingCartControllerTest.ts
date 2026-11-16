import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { Cookie } from "java:io.micronaut.http.cookie";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class ShoppingCartControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testTypeBinding(): Promise<void> {
        const request = HttpRequest.GET("/customBinding/typed")
            .cookie(Cookie.of("shoppingCart", '{"sessionId": 5, "total": 20}'));

        const body: { sessionId: string; total: number } = JSON.parse((await this.client.retrieve(request))!);

        Assertions.assertEquals("5", body.sessionId);
        Assertions.assertEquals(20, body.total);
    }
}
