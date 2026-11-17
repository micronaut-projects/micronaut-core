import { Property, Requires } from "java:io.micronaut.context.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { DefaultHttpClientConfiguration, HttpClient } from "java:io.micronaut.http.client";
import { ClientSslConfiguration } from "java:io.micronaut.http.ssl";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { URL } from "java:java.net";
import type { SSLSession } from "java:javax.net.ssl";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "HostnameVerifierSpec" })
@Property({ name: "micronaut.server.ssl.enabled", value: "true" })
@Property({ name: "micronaut.server.ssl.build-self-signed", value: "true" })
@Property({ name: "micronaut.server.ssl.port", value: "-1" })
@MicronautTest
export class HostnameVerifierSpec {
    @Inject
    private server!: EmbeddedServer;

    @Test
    async hostnameVerifier(): Promise<void> {
        const url = this.server.getURL();
        const accepting = client(url, (host, session) => host === "localhost");
        try {
            // a client that is created, and not injected, hands out the publisher: its one item is read
            let body: string | null = null;
            for await (const item of accepting.retrieve("/verified")) {
                body = item;
            }
            Assertions.assertEquals("ok", body);
        } finally {
            accepting.close();
        }
        const refusing = client(url, (host, session) => false);
        try {
            let refused = false;
            try {
                for await (const item of refusing.retrieve("/verified")) {
                }
            } catch (e) {
                refused = true;
            }
            Assertions.assertTrue(refused, "the verifier refuses the host");
        } finally {
            refusing.close();
        }
    }
}

function client(url: URL, verifier: (host: string, session: SSLSession) => boolean): HttpClient {
    // tag::hostnameVerifier[]
    const configuration = new DefaultHttpClientConfiguration();
    const ssl = new ClientSslConfiguration();
    ssl.setInsecureTrustAllCertificates(true); // only for the self-signed test certificate
    ssl.setEndpointIdentification(false);
    ssl.setHostnameVerifier(verifier); // <1>
    configuration.setSslConfiguration(ssl);
    const client = HttpClient.create(url, configuration);
    // end::hostnameVerifier[]
    return client;
}

@Requires({ property: "spec.name", value: "HostnameVerifierSpec" })
@Controller
export class VerifiedController {
    @Get("/verified")
    get(): string {
        return "ok";
    }
}
