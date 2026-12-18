/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.docs.client.isolated;

import com.sun.net.httpserver.HttpServer;
import io.micronaut.context.ApplicationContext;
import io.micronaut.http.client.HttpClientRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DocumentFetcherTest {

    private static final byte[] DOCUMENT = "the document".getBytes(StandardCharsets.UTF_8);

    private static HttpServer server;
    private static ApplicationContext context;

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/document", exchange -> {
            exchange.sendResponseHeaders(200, DOCUMENT.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(DOCUMENT);
            }
        });
        server.createContext("/moved", exchange -> {
            exchange.getResponseHeaders().add("Location", "/document");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();
        context = ApplicationContext.run();
    }

    @AfterAll
    static void stop() {
        context.close();
        server.stop(0);
    }

    @Test
    void fetchesTheDocument() throws URISyntaxException {
        try (TestServerFetcher fetcher = new TestServerFetcher(context.getBean(HttpClientRegistry.class))) {
            assertArrayEquals(DOCUMENT, fetcher.fetch(serverUrl("/document")));
        }
    }

    @Test
    void rejectsARedirectWithoutTheUrlInTheMessage() throws URISyntaxException {
        URI moved = serverUrl("/moved");
        try (TestServerFetcher fetcher = new TestServerFetcher(context.getBean(HttpClientRegistry.class))) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> fetcher.fetch(moved));
            assertEquals("Unexpected status 302", e.getMessage());
        }
    }

    @Test
    void rejectsDisallowedDestinationsBeforeSendingARequest() throws URISyntaxException {
        DocumentFetcher fetcher = context.getBean(DocumentFetcher.class);
        URI[] disallowed = {
            serverUrl("/document"), // plain http
            new URI("ftp", null, "example.com", -1, "/document", null, null),
            new URI("/document"), // relative
            new URI("https:document"), // no host
            new URI("https", null, "example.com", 8443, "/document", null, null)
        };
        for (URI url : disallowed) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> fetcher.fetch(url));
            assertFalse(e.getMessage().contains(url.toString()), e.getMessage());
        }
    }

    private static URI serverUrl(String path) throws URISyntaxException {
        String host = server.getAddress().getAddress().getHostAddress();
        return new URI("http", null, host, server.getAddress().getPort(), path, null, null);
    }

    /**
     * Lets the example reach the local plain HTTP test server, which its validation rejects.
     */
    private static final class TestServerFetcher extends DocumentFetcher implements AutoCloseable {
        TestServerFetcher(HttpClientRegistry<?> registry) {
            super(registry);
        }

        @Override
        protected void validate(URI documentUrl) {
            assertEquals(server.getAddress().getPort(), documentUrl.getPort());
        }
    }
}
