import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

async function statusOf(response: PromiseLike<unknown>): Promise<HttpStatus> {
    try {
        await response;
    } catch (e) {
        if (e instanceof HttpClientResponseException) {
            return e.getStatus();
        }
        throw e;
    }
    return HttpStatus.OK;
}

// The bulkhead and the time limit on routes: the application has one bulkhead for the route, whichever event loop
// serves a request, and the controller says what a refused request and a late one are answered.
@Property({ name: "spec.name", value: "ReportControllerTest" })
@MicronautTest
export class ReportControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async aRouteRunsOneRequestAtATime(): Promise<void> {
        // a request is sent when its result is awaited, which Promise.resolve does for the first
        const first = Promise.resolve(this.client.retrieve(HttpRequest.GET("/reports/busy")));
        await new Promise<void>(resolve => setTimeout(resolve, 150));

        const refused = statusOf(this.client.exchange(HttpRequest.GET("/reports/busy")));
        Assertions.assertEquals(HttpStatus.SERVICE_UNAVAILABLE, await refused);

        Assertions.assertEquals("rendered", await first);
        Assertions.assertEquals("rendered", await this.client.retrieve(HttpRequest.GET("/reports/busy")));
    }

    @Test
    async aRouteThatTakesTooLongIsAnsweredAtItsLimit(): Promise<void> {
        const start = Date.now();
        const status = await statusOf(this.client.exchange(HttpRequest.GET("/reports/slow")));

        Assertions.assertEquals(HttpStatus.GATEWAY_TIMEOUT, status);
        Assertions.assertTrue(Date.now() - start < 1500, "answered at the limit and not when the route ended");
    }
}
