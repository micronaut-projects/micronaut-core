import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "datavalidationparams" })
@MicronautTest
export class EmailControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    //tag::paramsvalidated[]
    @Test
    async testParametersAreValidated(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.GET("/email/send?subject=Hi&recipient="));
            Assertions.fail("a blank recipient is refused");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            const response = (e as HttpClientResponseException).getResponse();

            Assertions.assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
        }

        const response = await this.client.exchange(HttpRequest.GET("/email/send?subject=Hi&recipient=me@micronaut.example"));

        Assertions.assertEquals(HttpStatus.OK, response!.getStatus());
    }
    //end::paramsvalidated[]
}
