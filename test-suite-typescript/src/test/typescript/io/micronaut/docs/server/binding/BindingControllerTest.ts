import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { Cookie } from "java:io.micronaut.http.cookie";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class BindingControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testCookieBinding(): Promise<void> {
        let body = await this.client.retrieve(HttpRequest.GET("/binding/cookieName").cookie(Cookie.of("myCookie", "cookie value")));

        Assertions.assertNotNull(body);
        Assertions.assertEquals("cookie value", body);

        body = await this.client.retrieve(HttpRequest.GET("/binding/cookieInferred").cookie(Cookie.of("myCookie", "cookie value")));

        Assertions.assertNotNull(body);
        Assertions.assertEquals("cookie value", body);
    }

    @Test
    async testCookiesBinding(): Promise<void> {
        const body = await this.client.retrieve(HttpRequest.GET("/binding/cookieMultiple")
            .cookie(Cookie.of("myCookieA", "cookie A value"))
            .cookie(Cookie.of("myCookieB", "cookie B value")));

        Assertions.assertNotNull(body);
        Assertions.assertEquals('["cookie A value","cookie B value"]', body);
    }

    @Test
    async testHeaderBinding(): Promise<void> {
        let body = await this.client.retrieve(HttpRequest.GET("/binding/headerName").header("Content-Type", "test"));

        Assertions.assertNotNull(body);
        Assertions.assertEquals("test", body);

        body = await this.client.retrieve(HttpRequest.GET("/binding/headerInferred").header("Content-Type", "test"));

        Assertions.assertNotNull(body);
        Assertions.assertEquals("test", body);

        try {
            await this.client.retrieve(HttpRequest.GET("/binding/headerNullable"));
            Assertions.fail("a route that returns null is answered with 404");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(HttpStatus.NOT_FOUND, (e as HttpClientResponseException).getResponse().getStatus());
        }
    }

    @Test
    async testHeaderDateBinding(): Promise<void> {
        let body = await this.client.retrieve(HttpRequest.GET("/binding/date").header("date", "Tue, 3 Jun 2008 11:05:30 GMT"));

        Assertions.assertNotNull(body);
        Assertions.assertEquals("2008-06-03T11:05:30.000Z", body);

        body = await this.client.retrieve(HttpRequest.GET("/binding/dateFormat").header("date", "03/06/2008 11:05:30 AM GMT"));

        Assertions.assertNotNull(body);
        Assertions.assertEquals("2008-06-03T11:05:30.000Z", body);
    }
}
