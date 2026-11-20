import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Instant } from "java:java.time";
import { Collections } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class CurrentDateEndpointSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testReadCustomDateEndpoint(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/date"), JavaString);

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
    }

    @Test
    async testReadCustomDateEndpointWithArgument(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/date/current_date_is"), JavaString);

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertTrue(String(response!.body()).startsWith("current_date_is: "));
    }

    // issue https://github.com/micronaut-projects/micronaut-core/issues/883
    @Test
    async testReadWithProduces(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/date/current_date_is"), JavaString);

        Assertions.assertEquals(MediaType.TEXT_PLAIN_TYPE, response!.getContentType().get());
    }

    @Test
    async testWriteCustomDateEndpoint(): Promise<void> {
        const original = (await this.client.exchange(HttpRequest.GET("/date"), Instant))!.body()!;
        await new Promise(resolve => setTimeout(resolve, 5));

        const postResponse = await this.client.exchange(HttpRequest.POST("/date", Collections.emptyMap()), JavaString);

        Assertions.assertEquals(HttpStatus.OK.getCode(), postResponse!.code());
        Assertions.assertEquals("Current date reset", postResponse!.body());

        const reset = (await this.client.exchange(HttpRequest.GET("/date"), Instant))!.body()!;

        Assertions.assertTrue(reset.toEpochMilli() > original.toEpochMilli());
    }
}

@Property({ name: "custom.date.enabled", value: "false" })
@MicronautTest
export class CurrentDateEndpointDisabledSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testDisableEndpoint(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.GET("/date"), JavaString);
            Assertions.fail("the endpoint is disabled");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(HttpStatus.NOT_FOUND.getCode(), (e as HttpClientResponseException).getResponse().code());
        }
    }
}
