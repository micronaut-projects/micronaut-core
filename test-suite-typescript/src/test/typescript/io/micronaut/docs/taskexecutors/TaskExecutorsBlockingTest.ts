import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { UriBuilder } from "java:io.micronaut.http.uri";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "TaskExecutorsBlockingTest" })
@MicronautTest
export class TaskExecutorsBlockingTest {

    @Inject
    @Client("/")
    private httpClient!: HttpClient;

    @Test
    async testMethodAnnotatedWithTaskExecutorsBlocking(): Promise<void> {
        const request = HttpRequest.GET(UriBuilder.of("/hello").path("world").build()).accept(MediaType.TEXT_PLAIN);
        const response = await this.httpClient.exchange(request, JavaString);

        Assertions.assertEquals(HttpStatus.OK, response!.status());
        const txt = response!.getBody(JavaString);
        Assertions.assertTrue(txt.isPresent());
        Assertions.assertEquals("Hello World", txt.get());
    }
}
