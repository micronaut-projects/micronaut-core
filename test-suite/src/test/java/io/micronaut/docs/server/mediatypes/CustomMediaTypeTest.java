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
package io.micronaut.docs.server.mediatypes;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.MutableHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.codec.CodecException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Property(name = "spec.name", value = "CustomMediaTypeTest")
@MicronautTest
class CustomMediaTypeTest {

    @Inject
    BookClient bookClient;

    @Inject
    ShelfClient shelfClient;

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void theDeclarativeClientWritesAndReadsYaml() {
        Book book = new Book("The Stand", 1000);

        assertEquals(book, bookClient.save(book));
    }

    @Test
    void theServerReadsAndWritesYaml() {
        HttpResponse<String> response = client.toBlocking().exchange(
            HttpRequest.POST("/books", "title: The Stand\npages: 1000\n")
                .contentType(MediaType.APPLICATION_YAML_TYPE)
                .accept(MediaType.APPLICATION_YAML_TYPE), String.class);

        assertEquals(MediaType.APPLICATION_YAML_TYPE, response.getContentType().orElseThrow());
        assertEquals("---\ntitle: \"The Stand\"\npages: 1000\n", response.body());
    }

    @Test
    void invalidYamlIsABadRequest() {
        HttpRequest<String> request = HttpRequest.POST("/books", "title: [\n")
            .contentType(MediaType.APPLICATION_YAML_TYPE);

        var e = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().exchange(request));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
    }

    @Test
    void aFieldThatCannotBeBoundIsABadRequest() {
        HttpRequest<String> request = HttpRequest.POST("/books", "title: It\npages: many\n")
            .contentType(MediaType.APPLICATION_YAML_TYPE);

        var e = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().exchange(request));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
    }

    @Test
    void aliasesAreNotExpanded() {
        HttpRequest<String> withoutAlias = HttpRequest.POST("/shelf/numbers", "a: [1, 2]\nb: [1, 2]\n")
            .contentType(MediaType.APPLICATION_YAML_TYPE)
            .accept(MediaType.TEXT_PLAIN_TYPE);
        HttpRequest<String> withAlias = HttpRequest.POST("/shelf/numbers", "a: &a [1, 2]\nb: *a\n")
            .contentType(MediaType.APPLICATION_YAML_TYPE)
            .accept(MediaType.TEXT_PLAIN_TYPE);

        assertEquals("4 numbers", client.toBlocking().retrieve(withoutAlias));
        var e = assertThrows(HttpClientResponseException.class, () -> client.toBlocking().retrieve(withAlias));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
    }

    @Test
    void decimalsKeepTheirPrecision() {
        Map<String, BigDecimal> prices = Map.of("It", new BigDecimal("1.00000000000000000001"));
        HttpRequest<?> request = HttpRequest.POST("/shelf/prices", prices)
            .contentType(MediaType.APPLICATION_YAML_TYPE)
            .accept(MediaType.APPLICATION_YAML_TYPE);

        assertEquals(prices, client.toBlocking().retrieve(request, Argument.mapOf(String.class, BigDecimal.class)));
    }

    @Test
    void theClientWritesWhatItProducesAndReadsWhatItConsumes() {
        assertEquals(Map.of("summary", "It, 1138 pages"), shelfClient.summary(new Book("It", 1138)));
    }

    @Test
    void genericTypesAreWrittenAndRead() {
        HttpRequest<?> request = HttpRequest.GET("/shelf").accept(MediaType.APPLICATION_YAML_TYPE);

        assertEquals(
            List.of(new Book("It", 1138), new Book("Cujo", 319)),
            client.toBlocking().retrieve(request, Argument.listOf(Book.class)));
    }

    @Test
    void textThatIsAlreadyYamlIsWrittenAsItIs() {
        HttpRequest<?> request = HttpRequest.GET("/shelf/raw").accept(MediaType.APPLICATION_YAML_TYPE);

        assertEquals("title: It\n", client.toBlocking().retrieve(request));
    }

    @Test
    void yamlIsReadAsText() {
        HttpRequest<String> request = HttpRequest.POST("/shelf/raw", "title: It\n")
            .contentType(MediaType.APPLICATION_YAML_TYPE)
            .accept(MediaType.TEXT_PLAIN_TYPE);

        assertEquals("title: It\n", client.toBlocking().retrieve(request));
    }

    @Test
    void theWriterWithTheClosestTypeIsUsed() {
        assertEquals("custom JSON of It", client.toBlocking().retrieve("/shelf/first"));
        assertEquals("{\"size\":2}", client.toBlocking().retrieve("/shelf/size"));
    }

    @Requires(property = "spec.name", value = "CustomMediaTypeTest")
    @Controller(value = "/shelf", produces = MediaType.APPLICATION_YAML)
    static class ShelfController {

        @Get
        List<Book> list() {
            return List.of(new Book("It", 1138), new Book("Cujo", 319));
        }

        @Get(value = "/first", produces = MediaType.APPLICATION_JSON)
        Book first() {
            return new Book("It", 1138);
        }

        @Get(value = "/size", produces = MediaType.APPLICATION_JSON)
        Map<String, Integer> size() {
            return Map.of("size", 2);
        }

        @Post(value = "/summary", consumes = MediaType.APPLICATION_YAML, produces = MediaType.APPLICATION_JSON)
        Map<String, String> summary(@Body Book book) {
            return Map.of("summary", book.title() + ", " + book.pages() + " pages");
        }

        @Post(value = "/prices", consumes = MediaType.APPLICATION_YAML)
        Map<String, BigDecimal> prices(@Body Map<String, BigDecimal> prices) {
            return prices;
        }

        @Post(value = "/numbers", consumes = MediaType.APPLICATION_YAML, produces = MediaType.TEXT_PLAIN)
        String numbers(@Body Map<String, List<Integer>> numbers) {
            return numbers.values().stream().mapToInt(List::size).sum() + " numbers";
        }

        @Get("/raw")
        String raw() {
            return "title: It\n";
        }

        @Post(value = "/raw", consumes = MediaType.APPLICATION_YAML, produces = MediaType.TEXT_PLAIN)
        String echo(@Body String yaml) {
            return yaml;
        }
    }

    @Requires(property = "spec.name", value = "CustomMediaTypeTest")
    @Client("/shelf")
    interface ShelfClient {

        @Post("/summary")
        @Produces(MediaType.APPLICATION_YAML)
        @Consumes(MediaType.APPLICATION_JSON)
        Map<String, String> summary(@Body Book book);
    }

    @Requires(property = "spec.name", value = "CustomMediaTypeTest")
    @Singleton
    @Produces(MediaType.APPLICATION_JSON)
    static class BookJsonWriter implements MessageBodyWriter<Book> {

        @Override
        public void writeTo(Argument<Book> type,
                            MediaType mediaType,
                            Book book,
                            MutableHeaders outgoingHeaders,
                            OutputStream outputStream) throws CodecException {
            try {
                outputStream.write(("custom JSON of " + book.title()).getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new CodecException("Error writing book: " + e.getMessage(), e);
            }
        }
    }
}
