/*
 * Copyright 2017-2027 original authors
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
package io.micronaut.http.client.tck.tests;

import com.sun.net.httpserver.HttpServer;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.Headers;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.body.TypedMessageBodyReader;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A declarative client reads the body of a response without a {@code Content-Type} as the type
 * that the request accepts.
 */
@SuppressWarnings({
    "java:S5960", // We're allowed assertions, as these are used in tests only
    "checkstyle:MissingJavadocType",
    "checkstyle:DesignForExtension"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class NoContentTypeTest {
    public static final String SPEC_NAME = "NoContentTypeTest";

    private static final String PET = "{\"name\":\"Fred\"}";
    private static final String CUSTOM_TYPE = "application/x-pet";

    private HttpServer upstream;
    private ApplicationContext context;
    private PetClient client;

    @BeforeAll
    void start() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        respond("/pet", 200, PET);
        respond("/pets", 200, "[" + PET + "]");
        respond("/custom", 200, "pet:Fred");
        respond("/quoted", 200, "\"hello\"");
        respond("/date", 200, "2020-01-02");
        respond("/text", 200, "OK");
        respond("/error", 400, PET);
        respond("/typed", 200, PET, HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_OCTET_STREAM);
        respond("/redirect", 302, "", HttpHeaders.LOCATION, "/pet");
        upstream.start();
        context = ApplicationContext.run(Map.of(
            "spec.name", SPEC_NAME,
            "no-content-type.url", url()
        ));
        client = context.getBean(PetClient.class);
    }

    @AfterAll
    void stop() {
        if (context != null) {
            context.close();
        }
        if (upstream != null) {
            upstream.stop(0);
        }
    }

    private String url() {
        return "http://localhost:" + upstream.getAddress().getPort();
    }

    private void respond(String path, int status, String body, String... headers) {
        upstream.createContext(path, exchange -> {
            for (int i = 0; i < headers.length; i += 2) {
                exchange.getResponseHeaders().add(headers[i], headers[i + 1]);
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    @Test
    void readsJsonByDefault() throws Exception {
        Pet fred = new Pet("Fred");
        assertEquals(fred, client.pet());
        assertEquals(fred, client.response().body());
        assertEquals(Optional.of(fred), client.optional());
        assertEquals(List.of(fred), client.list());
        assertEquals(Map.of("name", "Fred"), client.map());
        assertEquals(fred, Mono.from(client.publisher()).block());
        assertEquals(fred, client.future().get());
    }

    @Test
    void readsTheTypeTheMethodConsumes() {
        assertEquals(new Pet("Fred"), client.custom());
        // the first type can't be read
        assertEquals(new Pet("Fred"), client.jsonOrCustom());
    }

    @Test
    void readsTheTypeOfAnAcceptHeader() {
        assertEquals(new Pet("Fred"), client.accept(CUSTOM_TYPE));
    }

    @Test
    void readsTheResponseAfterARedirect() {
        assertEquals(new Pet("Fred"), client.redirect());
    }

    @Test
    void readsTheErrorBody() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class, client::error);
        assertEquals(Optional.of(new Pet("Fred")), e.getResponse().getBody(Pet.class));
        assertEquals(Optional.of(PET), e.getResponse().getBody(String.class));
    }

    @Test
    void rawTypesAreNotDecoded() {
        assertEquals("\"hello\"", client.quoted());
        assertArrayEquals("\"hello\"".getBytes(StandardCharsets.UTF_8), client.quotedBytes());
    }

    @Test
    void aBodyOfAnotherTypeIsNotAnErrorInAResponse() {
        HttpResponse<Pet> response = client.textResponse();
        assertTrue(response.getBody().isEmpty());
        assertEquals(Optional.of("OK"), response.getBody(String.class));
        assertThrows(HttpClientResponseException.class, client::text);
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.JDK)
    void plainTextIsStillConvertedToASimpleValue() {
        assertEquals(Optional.of(LocalDate.of(2020, 1, 2)), client.date().getBody());
    }

    @Test
    @ClientDisabledCondition.ClientDisabled(httpClient = ClientDisabledCondition.NETTY)
    void plainTextIsNotMisreadAsJson() {
        // the JDK client does not convert the bytes, and the year must not be read as a number of days
        assertEquals(Optional.empty(), client.date().getBody());
    }

    @Test
    void aTypeThatIsNotAcceptableIsNotAssumed() {
        assertTrue(client.acceptResponse("application/json;q=0").getBody().isEmpty());
        assertEquals(new Pet("Fred"), client.acceptResponse("application/json;q=0.5").body());
    }

    @Test
    void aMediaRangeIsNotAssumed() {
        assertTrue(client.any().getBody().isEmpty());
    }

    @Test
    void theContentTypeOfTheResponseWins() {
        assertTrue(client.typed().getBody().isEmpty());
    }

    @Test
    void theLowLevelClientAssumesNothing() throws IOException {
        try (HttpClient httpClient = context.createBean(HttpClient.class, URI.create(url()).toURL())) {
            HttpRequest<?> request = HttpRequest.GET("/pet").accept(MediaType.APPLICATION_JSON_TYPE);
            assertTrue(httpClient.toBlocking().exchange(request, Pet.class).getBody().isEmpty());
        }
    }

    @Introspected
    public record Pet(String name) {
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Client("${no-content-type.url}")
    interface PetClient {
        @Get("/pet")
        Pet pet();

        @Get("/pet")
        HttpResponse<Pet> response();

        @Get("/pet")
        Optional<Pet> optional();

        @Get("/pets")
        List<Pet> list();

        @Get("/pet")
        Map<String, Object> map();

        @Get("/pet")
        @SingleResult
        Publisher<Pet> publisher();

        @Get("/pet")
        CompletableFuture<Pet> future();

        @Get("/custom")
        @Consumes(CUSTOM_TYPE)
        Pet custom();

        @Get("/custom")
        @Consumes({MediaType.APPLICATION_JSON, CUSTOM_TYPE})
        Pet jsonOrCustom();

        @Get("/custom")
        Pet accept(@Header(HttpHeaders.ACCEPT) String accept);

        @Get("/pet")
        HttpResponse<Pet> acceptResponse(@Header(HttpHeaders.ACCEPT) String accept);

        @Get("/redirect")
        Pet redirect();

        @Get("/error")
        Pet error();

        @Get("/quoted")
        String quoted();

        @Get("/quoted")
        byte[] quotedBytes();

        @Get("/text")
        Pet text();

        @Get("/text")
        HttpResponse<Pet> textResponse();

        @Get("/date")
        HttpResponse<LocalDate> date();

        @Get("/pet")
        @Consumes(MediaType.ALL)
        HttpResponse<Pet> any();

        @Get("/typed")
        HttpResponse<Pet> typed();
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Singleton
    @Consumes(CUSTOM_TYPE)
    static final class PetReader implements TypedMessageBodyReader<Pet> {
        @Override
        public Argument<Pet> getType() {
            return Argument.of(Pet.class);
        }

        @Override
        public Pet read(Argument<Pet> type, MediaType mediaType, Headers httpHeaders, ByteBuffer<?> byteBuffer) {
            return new Pet(byteBuffer.toString(StandardCharsets.UTF_8).substring("pet:".length()));
        }

        @Override
        public Pet read(Argument<Pet> type, MediaType mediaType, Headers httpHeaders, InputStream inputStream) {
            throw new UnsupportedOperationException();
        }
    }
}
