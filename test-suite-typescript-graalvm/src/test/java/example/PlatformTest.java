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
package example;

import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What the run time offers TypeScript beside the Java API works in a native image as on the JVM: fetch, a digest of
 * crypto.subtle, and the modules node:events and node:buffer.
 */
class PlatformTest {

    private static EmbeddedServer server;
    private static HttpClient client;

    @BeforeAll
    static void start() {
        server = ApplicationContext.run(EmbeddedServer.class, Map.of("micronaut.server.port", -1));
        client = HttpClient.newHttpClient();
    }

    @AfterAll
    static void stop() {
        client.close();
        server.close();
    }

    @Test
    void fetchSendsWithTheClientOfTheApplication() throws Exception {
        HttpResponse<String> response = get("/platform/fetched/Dune");

        assertEquals(200, response.statusCode(), response.body());
        assertEquals("200 application/json Dune 412", response.body());
    }

    @Test
    void cryptoSubtleComputesADigest() throws Exception {
        HttpResponse<String> response = get("/platform/digest/abc");

        assertEquals(200, response.statusCode(), response.body());
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", response.body());
    }

    @Test
    void anEmitterOfNodeEventsHearsWhatABufferEncodes() throws Exception {
        HttpResponse<String> response = get("/platform/node/hi");

        assertEquals(200, response.statusCode(), response.body());
        assertEquals("aGk=, once aGk=, 6869", response.body());
    }

    private static HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + server.getPort() + path)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
