import { Property, Value } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { Cookie } from "java:io.micronaut.http.cookie";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { URI } from "java:java.net";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";

@MicronautTest
@Property({ name: "spec.name", value: "ConditionRoutesTest" })
@Property({ name: "management.port", value: "${random.port}" })
export class ConditionRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private server!: EmbeddedServer;

    @Value("${management.port}")
    private managementPort!: int;

    private async statusOf(request: HttpRequest<unknown>): Promise<HttpStatus> {
        try {
            await this.client.retrieve(request);
        } catch (e) {
            if (e instanceof HttpClientResponseException) {
                return e.getStatus();
            }
            throw e;
        }
        return Assertions.fail("the request is refused");
    }

    @Test
    async aConditionSelectsTheRoute(): Promise<void> {
        Assertions.assertEquals("search", await this.client.retrieve(HttpRequest.GET("/search")));
        Assertions.assertEquals("beta search", await this.client.retrieve(HttpRequest.GET("/search").header("X-Beta", "on")));
        Assertions.assertEquals("beta search", await this.client.retrieve(HttpRequest.GET("/search?beta=true")));
    }

    @Test
    async aConstraintOnThePathVariables(): Promise<void> {
        Assertions.assertEquals("stock of north", await this.client.retrieve(HttpRequest.GET("/shops/north/stock")));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.statusOf(HttpRequest.GET("/shops/west/stock")));
        Assertions.assertEquals("item 5", await this.client.retrieve(HttpRequest.GET("/items/5")));
        Assertions.assertEquals("item named lamp", await this.client.retrieve(HttpRequest.GET("/items/lamp")));
        Assertions.assertEquals("item named -1", await this.client.retrieve(HttpRequest.GET("/items/-1")));
    }

    @Test
    async declarativeConditionsAndMatchers(): Promise<void> {
        Assertions.assertEquals("download app.zip", await this.client.retrieve(HttpRequest.GET("/downloads/app.zip").header("X-Channel", "Canary")));
        Assertions.assertEquals("download app.zip", await this.client.retrieve(HttpRequest.GET("/downloads/app.zip").cookie(Cookie.of("channel", "beta"))));
        // the address of the peer, not a forwarded one
        Assertions.assertEquals("download app.zip", await this.client.retrieve(HttpRequest.GET("/downloads/app.zip").header("X-Channel", "beta").header("X-Forwarded-For", "203.0.113.9")));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.statusOf(HttpRequest.GET("/downloads/app.zip")));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.statusOf(HttpRequest.GET("/downloads/app.txt").header("X-Channel", "beta")));
    }

    @Test
    async aConditionOnTheBodySelectsTheRoute(): Promise<void> {
        Assertions.assertEquals("express order 1", await this.client.retrieve(HttpRequest.POST("/orders", { kind: "express", id: 1 })));
        Assertions.assertEquals("order 2", await this.client.retrieve(HttpRequest.POST("/orders", { kind: "standard", id: 2 })));
        Assertions.assertEquals("csv import", await this.client.retrieve(HttpRequest.POST("/imports", "id,name\n1,lamp").contentType(MediaType.TEXT_PLAIN_TYPE)));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.statusOf(HttpRequest.POST("/imports", "name,id").contentType(MediaType.TEXT_PLAIN_TYPE)));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.statusOf(HttpRequest.POST("/imports", "id," + "x".repeat(2048)).contentType(MediaType.TEXT_PLAIN_TYPE)));
        Assertions.assertEquals("payment of alice", await this.client.retrieve(HttpRequest.POST("/payments", { customer: "alice" })));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.statusOf(HttpRequest.POST("/payments", { customer: "bob" })));
    }

    @Test
    async aFilterReadsTheAttributesOfTheRoute(): Promise<void> {
        Assertions.assertEquals("daily report", await this.client.retrieve(HttpRequest.GET("/reports/daily").header("X-Role", "auditor")));
        Assertions.assertEquals(HttpStatus.FORBIDDEN, await this.statusOf(HttpRequest.GET("/reports/salaries").header("X-Role", "auditor")));
        Assertions.assertEquals("salaries", await this.client.retrieve(HttpRequest.GET("/reports/salaries").header("X-Role", "admin")));
    }

    @Test
    async aRouteOnAnotherPort(): Promise<void> {
        Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.statusOf(HttpRequest.GET("/management/health")));
        const management = HttpClient.create(URI.create("http://" + this.server.getHost() + ":" + this.managementPort).toURL());
        try {
            const answers: (string | null)[] = [];
            for await (const answer of management.retrieve(HttpRequest.GET("/management/health"))) {
                answers.push(answer);
            }
            Assertions.assertEquals("UP", answers.join());
        } finally {
            management.close();
        }
    }
}
