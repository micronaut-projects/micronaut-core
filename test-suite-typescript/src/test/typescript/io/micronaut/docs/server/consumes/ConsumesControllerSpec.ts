import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "consumesspec" })
@MicronautTest
export class ConsumesControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    private post(path: string, contentType: string) {
        return this.client.exchange(HttpRequest.POST(path, '{"title":"The Stand","pages":1000}').contentType(contentType));
    }

    @Test
    async testConsumes(): Promise<void> {
        try {
            await this.post("/consumes", MediaType.APPLICATION_FORM_URLENCODED);
            Assertions.fail("a form is not what the route consumes");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, (e as HttpClientResponseException).getStatus());
        }
        Assertions.assertEquals(HttpStatus.OK, (await this.post("/consumes", MediaType.APPLICATION_JSON))!.getStatus());
        Assertions.assertEquals(HttpStatus.OK, (await this.post("/consumes/multiple", MediaType.APPLICATION_FORM_URLENCODED))!.getStatus());
        Assertions.assertEquals(HttpStatus.OK, (await this.post("/consumes/multiple", MediaType.APPLICATION_JSON))!.getStatus());
        Assertions.assertEquals(HttpStatus.OK, (await this.post("/consumes/member", MediaType.TEXT_PLAIN))!.getStatus());
    }
}
