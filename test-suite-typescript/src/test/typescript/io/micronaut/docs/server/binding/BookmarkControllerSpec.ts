import { HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { UriTemplate } from "java:io.micronaut.http.uri";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { HashMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class BookmarkControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testBindingPagination(): Promise<void> {
        const template = new UriTemplate("/api/bookmarks/list{?offset,max,sort,order}");
        const params = new HashMap<string, any>();
        params.put("offset", 0);
        params.put("max", 10);

        const response = await this.client.exchange(template.expand(params));

        Assertions.assertEquals(HttpStatus.OK, response!.status());
    }
}
