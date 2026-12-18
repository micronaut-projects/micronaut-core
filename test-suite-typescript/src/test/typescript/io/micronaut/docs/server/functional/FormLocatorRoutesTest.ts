import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "FormLocatorRoutesTest" })
@MicronautTest
export class FormLocatorRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theLocatorAndTheLocatedRouteReadTheForm(): Promise<void> {
        Assertions.assertEquals("ann added tea", await this.client.retrieve(HttpRequest.POST("/carts/items", "customer=ann&item=tea")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE)));
        // not a form: located with the empty form
        Assertions.assertEquals("guest", await this.client.retrieve(HttpRequest.GET("/carts")));
    }
}
