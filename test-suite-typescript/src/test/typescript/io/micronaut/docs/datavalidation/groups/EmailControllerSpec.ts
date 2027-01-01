import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Email } from "./Email";

@Property({ name: "spec.name", value: "datavalidationgroups" })
@MicronautTest
export class EmailControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    //tag::pojovalidateddefault[]
    @Test
    async testPojoValidation_defaultGroup(): Promise<void> {
        try {
            const email = new Email();
            email.subject = "";
            email.recipient = "";
            await this.client.exchange(HttpRequest.POST("/email/createDraft", email));
            Assertions.fail("a draft without a subject is refused");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            const response = (e as HttpClientResponseException).getResponse();

            Assertions.assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
        }

        const email = new Email();
        email.subject = "Hi";
        email.recipient = "";
        const response = await this.client.exchange(HttpRequest.POST("/email/createDraft", email));

        Assertions.assertEquals(HttpStatus.OK, response!.getStatus());
    }
    //end::pojovalidateddefault[]

    //tag::pojovalidatedfinal[]
    @Test
    async testPojoValidation_finalValidationGroup(): Promise<void> {
        try {
            const email = new Email();
            email.subject = "Hi";
            email.recipient = "";
            await this.client.exchange(HttpRequest.POST("/email/send", email));
            Assertions.fail("an email without a recipient is refused");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            const response = (e as HttpClientResponseException).getResponse();

            Assertions.assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
        }

        const email = new Email();
        email.subject = "Hi";
        email.recipient = "me@micronaut.example";
        const response = await this.client.exchange(HttpRequest.POST("/email/send", email));

        Assertions.assertEquals(HttpStatus.OK, response!.getStatus());
    }
    //end::pojovalidatedfinal[]
}
