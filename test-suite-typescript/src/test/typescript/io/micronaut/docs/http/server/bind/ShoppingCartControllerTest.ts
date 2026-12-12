import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { Cookie } from "java:io.micronaut.http.cookie";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Map as JavaMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class ShoppingCartControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testBindingBadCredentials(): Promise<void> {
        const request = HttpRequest.GET("/customBinding/annotated")
            .cookie(Cookie.of("shoppingCart", "{}"));

        try {
            await this.client.exchange(request);
            Assertions.fail("the cookie has no session id");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            const responseException = e as HttpClientResponseException;

            const embedded = responseException.getResponse().getBody(JavaMap).get().get("_embedded");
            const message = embedded.get("errors").get(0).get("message");

            Assertions.assertEquals("Required ShoppingCart [sessionId] not specified", message);
        }
    }

    @Test
    async testAnnotationBinding(): Promise<void> {
        const request = HttpRequest.GET("/customBinding/annotated")
            .cookie(Cookie.of("shoppingCart", '{"sessionId": 5}'));
        const response = await this.client.retrieve(request);

        Assertions.assertEquals("Session:5", response);
    }

    @Test
    async testTypeBinding(): Promise<void> {
        const request = HttpRequest.GET("/customBinding/typed")
            .cookie(Cookie.of("shoppingCart", '{"sessionId": 5, "total": 20}'));

        const body: { sessionId: string; total: number } = JSON.parse((await this.client.retrieve(request))!);

        Assertions.assertEquals("5", body.sessionId);
        Assertions.assertEquals(20, body.total);
    }
}
