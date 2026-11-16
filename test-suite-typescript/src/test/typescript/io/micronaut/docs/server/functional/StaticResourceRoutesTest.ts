import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@Property({ name: "spec.name", value: "StaticResourceRoutesTest" })
@Property({ name: "site.directory", value: "src/test/resources/functional-static/site" })
export class StaticResourceRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theRoutesServeStaticResources(): Promise<void> {
        const css = await this.client.exchange(HttpRequest.GET("/assets/css/site.css"), JavaString);
        Assertions.assertEquals(HttpStatus.OK, css!.getStatus());
        Assertions.assertEquals("body { color: teal; }\n", css!.body());
        Assertions.assertEquals("text/css", css!.getContentType().orElseThrow().getName());
        Assertions.assertEquals("true", css!.getHeaders().get("X-Assets"));
        Assertions.assertEquals("public, max-age=31536000, immutable", css!.getHeaders().get("Cache-Control"));

        const hello = await this.client.exchange(HttpRequest.GET("/site/hello.txt"), JavaString);
        Assertions.assertEquals(HttpStatus.OK, hello!.getStatus());
        Assertions.assertEquals("Hello from the file system\n", hello!.body());
        Assertions.assertEquals("text/plain", hello!.getContentType().orElseThrow().getName());

        // the index file at the prefix of the group, with the content type of the file, not of the group
        const manual = await this.client.exchange(HttpRequest.GET("/manual"), JavaString);
        Assertions.assertEquals(HttpStatus.OK, manual!.getStatus());
        Assertions.assertEquals("<h1>Manual</h1>\n", manual!.body());
        Assertions.assertEquals("text/html", manual!.getContentType().orElseThrow().getName());
        Assertions.assertEquals("true", manual!.getHeaders().get("X-Manual"));

        // a hidden file, served by the route that serves them
        const security = await this.client.exchange(HttpRequest.GET("/public/.well-known/security.txt"), JavaString);
        Assertions.assertEquals(HttpStatus.OK, security!.getStatus());
        Assertions.assertEquals("Contact: mailto:security@example.com\n", security!.body());

        // a missing file, and paths that try to leave the directory, are not found
        for (const path of ["/assets/missing.css", "/assets/../secret.txt", "/assets/%2e%2e/secret.txt",
            "/assets/..%2fsecret.txt", "/site/..%2f..%2fsecret.txt", "/site/.well-known/security.txt"]) {
            try {
                await this.client.exchange(HttpRequest.GET(path), JavaString);
                Assertions.fail("the request did not fail: " + path);
            } catch (e) {
                if (!(e instanceof HttpClientResponseException)) {
                    throw e;
                }
                Assertions.assertEquals(HttpStatus.NOT_FOUND, e.getStatus(), path);
            }
        }
    }
}
