import { HttpHeaders, HttpRequest, HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { Body, Consumes, Controller, Get, Post, Produces } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class ProxyRequestSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testProxyGetRequestFromFilter(): Promise<void> {
        const response = await this.client.exchange("/proxy/get", JavaString);

        Assertions.assertEquals("YYY", response!.header("X-My-Response-Header"));
        Assertions.assertEquals("good XXX", response!.body());

        try {
            await this.client.exchange("/proxy/notThere", JavaString);
            Assertions.fail("expected the response of a page that is not there");
        } catch (e) {
            if (!(e instanceof HttpClientResponseException)) {
                throw e;
            }
            Assertions.assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
            Assertions.assertEquals("YYY", e.getResponse().header("X-My-Response-Header"));
        }
    }

    @Test
    async testProxyPostRequestFromFilter(): Promise<void> {
        const response = await this.client.exchange(
            HttpRequest.POST("/proxy/post/text", "John").contentType(MediaType.TEXT_PLAIN), JavaString);

        Assertions.assertEquals("YYY", response!.header("X-My-Response-Header"));
        Assertions.assertEquals("Hello John XXX", response!.body());

        const empty = await this.client.exchange(
            HttpRequest.POST("/proxy/post/nobody", "John").contentType(MediaType.TEXT_PLAIN), JavaString);

        Assertions.assertEquals(HttpStatus.NO_CONTENT, empty!.status());
    }
}

@Controller("/real")
export class TargetController {
    @Get("/get")
    @Produces(MediaType.TEXT_PLAIN)
    index(headers: HttpHeaders): string {
        return "good " + headers.get("X-My-Request-Header");
    }

    @Post("/post/text")
    @Produces(MediaType.TEXT_PLAIN)
    @Consumes(MediaType.TEXT_PLAIN)
    text(headers: HttpHeaders, @Body body: string): string {
        return "Hello " + body + " " + headers.get("X-My-Request-Header");
    }

    @Post("/post/nobody")
    @Produces(MediaType.TEXT_PLAIN)
    @Consumes(MediaType.TEXT_PLAIN)
    noBody(headers: HttpHeaders, @Body body: string): HttpResponse<any> {
        return HttpResponse.noContent();
    }
}
