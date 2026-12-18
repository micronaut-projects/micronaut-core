import { HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { UriTemplate } from "java:io.micronaut.http.uri";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { HashMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class MovieTicketControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testBindingBean(): Promise<void> {
        const template = new UriTemplate("/api/movie/ticket/terminator{?minPrice,maxPrice}");
        const params = new HashMap<string, any>();
        params.put("minPrice", 5.0);
        params.put("maxPrice", 20.0);

        const response = await this.client.exchange(template.expand(params));

        Assertions.assertEquals(HttpStatus.OK, response!.status());
    }
}
