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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An application written in TypeScript serves requests, on the JVM and in a native image.
 */
class BookApplicationTest {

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
    void aControllerAnswersWithADataClassAsJson() throws Exception {
        HttpResponse<String> response = get("/books/Dune");

        assertEquals(200, response.statusCode());
        assertEquals("{\"title\":\"Dune\",\"pages\":412}", response.body());
        assertEquals("application/json", response.headers().firstValue("Content-Type").orElse(null));
    }

    @Test
    void anAsyncRouteAnswersOnceItsPromiseSettles() throws Exception {
        HttpResponse<String> response = get("/books/later/Emma");

        assertEquals(200, response.statusCode());
        assertEquals("{\"title\":\"Emma\",\"pages\":474}", response.body());
    }

    @Test
    void aRouteCallsAJavaBeanAndTheObjectItHandsOut() throws Exception {
        HttpResponse<String> response = get("/books/stock/Dune");

        assertEquals(200, response.statusCode());
        assertEquals("4 copies of Dune, shelf D3", response.body());
    }

    @Test
    void dataThatHoldsDataIsWrittenAsJson() throws Exception {
        HttpResponse<String> response = get("/books");

        assertEquals(200, response.statusCode());
        assertEquals("{\"name\":\"all\",\"featured\":{\"title\":\"Emma\",\"pages\":474},"
            + "\"books\":[{\"title\":\"Dune\",\"pages\":412},{\"title\":\"Emma\",\"pages\":474}]}", response.body());
    }

    @Test
    void aFunctionIsHandedToAJavaMethodOfTheJdk() throws Exception {
        assertEquals("shelf D3", get("/books/shelf/Dune").body());
        assertEquals("no shelf", get("/books/shelf/Emma").body());
    }

    @Test
    void aFunctionIsHandedToAFunctionalInterfaceOfTheApplication() throws Exception {
        HttpResponse<String> response = get("/books/price/Dune");

        assertEquals(200, response.statusCode());
        assertEquals("12", response.body());
    }

    @Test
    void anObjectOfAJavaClassIsCreatedAndAConstantRead() throws Exception {
        assertEquals("tagged fiction", get("/books/tag/fiction").body());
        assertEquals("tagged none", get("/books/tag/none").body());
    }

    @Test
    void aFutureOfJavaIsAwaited() throws Exception {
        HttpResponse<String> response = get("/books/count/Emma");

        assertEquals(200, response.statusCode());
        assertEquals("4 copies", response.body());
    }

    @Test
    void aJavaExceptionIsCaughtAndRead() throws Exception {
        HttpResponse<String> response = get("/books/reserve/Dune");

        assertEquals(200, response.statusCode());
        assertEquals("refused: Dune cannot be reserved", response.body());
    }

    @Test
    void aStaticMethodOfJavaIsGivenAConstantOfAnEnum() throws Exception {
        HttpResponse<String> response = post("/books/later", "{\"title\":\"Ulysses\",\"pages\":730}");

        assertEquals(202, response.statusCode());
        assertEquals("{\"title\":\"Ulysses\",\"pages\":730}", response.body());
    }

    @Test
    void aRouteReadsTheRequestOfTheServer() throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri("/books/agent")).header("User-Agent", "native-test").build(),
            HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertEquals("native-test", response.body());
    }

    @Test
    void aValidBodyIsBoundToTheDataClass() throws Exception {
        HttpResponse<String> response = post("/books", "{\"title\":\"Ulysses\",\"pages\":730}");

        assertEquals(201, response.statusCode());
        assertEquals("{\"title\":\"Ulysses\",\"pages\":730}", response.body());
    }

    @Test
    void anInvalidBodyIsRefused() throws Exception {
        HttpResponse<String> response = post("/books", "{\"title\":\"\",\"pages\":0}");

        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("book.title: must not be blank"), response.body());
        assertTrue(response.body().contains("book.pages: must be greater than or equal to 1"), response.body());
    }

    @Test
    void anErrorClassIsMappedToAStatus() throws Exception {
        HttpResponse<String> response = get("/books/Missing");

        assertEquals(404, response.statusCode());
        assertEquals("{\"message\":\"no book called Missing\"}", response.body());
    }

    @Test
    void anErrorOfAnAsyncRouteIsMappedToAStatus() throws Exception {
        HttpResponse<String> response = get("/books/later/Missing");

        assertEquals(404, response.statusCode());
        assertEquals("{\"message\":\"no book called Missing\"}", response.body());
    }

    private static HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, String json) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static URI uri(String path) {
        return URI.create("http://localhost:" + server.getPort() + path);
    }
}
