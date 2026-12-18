// tag::imports[]
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
// end::imports[]

// tag::startclass[]
@MicronautTest // <1> <2>
export class IssuesControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;
    // end::startclass[]

    // tag::normal[]
    @Test
    async testIssue(): Promise<void> {
        const body = await this.client.retrieve("/issues/12"); // <3>

        Assertions.assertNotNull(body);
        Assertions.assertEquals("Issue # 12!", body); // <4>
    }

    @Test
    async testIssueFromId(): Promise<void> {
        const body = await this.client.retrieve("/issues/issue/13");

        Assertions.assertNotNull(body);
        Assertions.assertEquals("Issue # 13!", body); // <5>
    }

    @Test
    async testShowWithInvalidInteger(): Promise<void> {
        try {
            await this.client.exchange("/issues/hello");
            Assertions.fail("hello is no number");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(400, (e as HttpClientResponseException).getStatus().getCode()); // <6>
        }
    }

    @Test
    async testIssueWithoutNumber(): Promise<void> {
        try {
            await this.client.exchange("/issues/");
            Assertions.fail("the route needs a number");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(404, (e as HttpClientResponseException).getStatus().getCode()); // <7>
        }
    }
    // end::normal[]

    // tag::defaultvalue[]
    @Test
    async testDefaultIssue(): Promise<void> {
        const body = await this.client.retrieve("/issues/default");

        Assertions.assertNotNull(body);
        Assertions.assertEquals("Issue # 0!", body); // <1>
    }

    @Test
    async testNotDefaultIssue(): Promise<void> {
        const body = await this.client.retrieve("/issues/default/1");

        Assertions.assertNotNull(body);
        Assertions.assertEquals("Issue # 1!", body); // <2>
    }
    // end::defaultvalue[]

// tag::endclass[]
}
// end::endclass[]
