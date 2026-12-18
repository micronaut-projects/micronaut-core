import { Property } from "java:io.micronaut.context.annotation";
import { HttpHeaders, HttpMethod, HttpRequest, MediaType, MutableHttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { UriBuilder } from "java:io.micronaut.http.uri";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "CorsControllerSpec" })
@MicronautTest
export class CorsControllerTest {
    @Inject
    @Client("/")
    private httpClient!: HttpClient;

    @Test
    async crossOriginWithAllowedOrigin(): Promise<void> {
        const request = preflight(UriBuilder.of("/hello"), "https://myui.com", HttpMethod.GET);

        await this.httpClient.exchange(request);
    }

    @Test
    async crossOriginWithNotAllowedOrigin(): Promise<void> {
        const request = preflight(UriBuilder.of("/hello"), "https://google.com", HttpMethod.GET);

        let refused = false;
        try {
            await this.httpClient.exchange(request);
        } catch (e) {
            refused = e instanceof HttpClientResponseException;
        }
        Assertions.assertTrue(refused);
    }
}

function preflight(uriBuilder: UriBuilder, originValue: string, method: HttpMethod): MutableHttpRequest<any> {
    return HttpRequest.OPTIONS(uriBuilder.build())
        .header(HttpHeaders.ACCEPT, MediaType.TEXT_PLAIN)
        .header(HttpHeaders.ORIGIN, originValue)
        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method.name());
}
