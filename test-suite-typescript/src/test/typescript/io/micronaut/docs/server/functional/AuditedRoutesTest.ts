import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@Property({ name: "spec.name", value: "AuditedRoutesTest" })
@Property({ name: "micronaut.router.versioning.enabled", value: "true" })
@Property({ name: "micronaut.router.versioning.header.enabled", value: "true" })
export class AuditedRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theAnnotationsOfARouteBindAFilter(): Promise<void> {
        const payment = await this.client.exchange(HttpRequest.POST("/payments/10", ""), JavaString);
        Assertions.assertEquals("paid 10", payment!.body());
        Assertions.assertEquals("true", payment!.getHeaders().get("X-Audited"));

        const refund = await this.client.exchange(HttpRequest.POST("/refunds/5", ""), JavaString);
        Assertions.assertEquals("refunded 5", refund!.body());
        Assertions.assertEquals("true", refund!.getHeaders().get("X-Audited"));

        const prices = await this.client.exchange(HttpRequest.GET("/prices"), JavaString);
        Assertions.assertEquals("prices", prices!.body());
        Assertions.assertNull(prices!.getHeaders().get("X-Audited"));
    }

    @Test
    async theVersionAnnotationOfARouteSelectsIt(): Promise<void> {
        const v1 = await this.client.exchange(HttpRequest.GET("/receipts/7").header("X-API-VERSION", "1"), JavaString);
        Assertions.assertEquals("receipt v1 7", v1!.body());
        Assertions.assertNull(v1!.getHeaders().get("X-Audited"));

        const v2 = await this.client.exchange(HttpRequest.GET("/receipts/7").header("X-API-VERSION", "2"), JavaString);
        Assertions.assertEquals("receipt v2 7", v2!.body());
        Assertions.assertEquals("true", v2!.getHeaders().get("X-Audited"));
    }

    @Test
    async theRoutesOfAGroupHaveItsExecutorAndAnnotations(): Promise<void> {
        const users = await this.client.exchange(HttpRequest.GET("/admin/users").header("X-API-VERSION", "2"), JavaString);
        // the blocking executor, not the event loop
        Assertions.assertFalse(`${users!.body()}`.includes("EventLoop"), `${users!.body()}`);
        Assertions.assertEquals("true", users!.getHeaders().get("X-Audited"));

        const deleted = await this.client.exchange(HttpRequest.DELETE("/admin/users/3").header("X-API-VERSION", "2"), JavaString);
        Assertions.assertEquals("deleted 3", deleted!.body());
        Assertions.assertEquals("true", deleted!.getHeaders().get("X-Audited"));

        // the routes of the group answer the version 2 only
        try {
            await this.client.exchange(HttpRequest.GET("/admin/users").header("X-API-VERSION", "1"), JavaString);
            Assertions.fail("the group answers the version 2 only");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(HttpStatus.NOT_FOUND, (e as HttpClientResponseException).getStatus());
        }
    }

    @Test
    async aDeclaredRoute(): Promise<void> {
        Assertions.assertEquals("balance of main", await this.client.retrieve(HttpRequest.GET("/balance/main")));
    }
}
