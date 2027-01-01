import { Property } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@Property({ name: "spec.name", value: "ErrorRoutesTest" })
export class ErrorRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async aGlobalErrorRoute(): Promise<void> {
        const error = await this.fails(HttpRequest.GET("/orders/5"));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, error.getStatus());
        Assertions.assertEquals("No order 5", body(error).error);
    }

    @Test
    async aGlobalStatusRoute(): Promise<void> {
        const error = await this.fails(HttpRequest.GET("/nothing/here"));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, error.getStatus());
        Assertions.assertEquals("Nothing at /nothing/here", body(error).error);
    }

    @Test
    async theErrorRoutesOfAGroupAreLocalToItsRoutes(): Promise<void> {
        Assertions.assertEquals("ordered 2", await this.client.retrieve(HttpRequest.POST("/checkout/2", "")));

        const invalid = await this.fails(HttpRequest.POST("/checkout/0", ""));
        Assertions.assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatus());
        Assertions.assertEquals("quantity must be positive", body(invalid).invalid);

        const conflict = await this.fails(HttpRequest.POST("/checkout/11", ""));
        Assertions.assertEquals(HttpStatus.CONFLICT, conflict.getStatus());
        Assertions.assertEquals("not enough stock", body(conflict).conflict);

        // the error route of the group does not answer for a route outside of it
        const outside = await this.fails(HttpRequest.GET("/pricing/0"));
        Assertions.assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, outside.getStatus());
    }

    private async fails(request: HttpRequest<unknown>): Promise<HttpClientResponseException> {
        try {
            await this.client.retrieve(request);
        } catch (e) {
            if (e instanceof HttpClientResponseException) {
                return e;
            }
            throw e;
        }
        return Assertions.fail("the request fails");
    }
}

function body(error: HttpClientResponseException): Record<string, string> {
    return JSON.parse(error.getResponse().getBody(Argument.STRING).get());
}
