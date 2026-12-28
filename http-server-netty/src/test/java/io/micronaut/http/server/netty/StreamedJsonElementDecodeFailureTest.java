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
package io.micronaut.http.server.netty;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.body.AsyncRequestBody;
import io.micronaut.http.body.ChunkedMessageBodyReader;
import io.micronaut.http.body.PieceReader;
import io.micronaut.http.codec.CodecException;
import io.micronaut.http.simple.SimpleHttpHeaders;
import io.micronaut.jackson.databind.JacksonDatabindMapper;
import io.micronaut.json.JsonFeatures;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonStreamConfig;
import io.micronaut.json.JsonValueBatchReader;
import io.micronaut.json.body.JsonMessageHandler;
import io.micronaut.json.body.JsonStreamMessageHandler;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.runtime.server.EmbeddedServer;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An element of a streamed JSON body that does not decode is a bad request, also with a
 * {@link JsonMapper} that fails with a checked {@link IOException}, as Micronaut Serialization
 * does: the element is decoded like a whole body is, and its failure is answered alike.
 */
class StreamedJsonElementDecodeFailureTest {

    private static final String SPEC_NAME = "StreamedJsonElementDecodeFailureTest";
    private static final int LIMIT = 1024;

    static Stream<Arguments> cases() {
        List<Arguments> cases = new ArrayList<>();
        for (boolean batch : new boolean[]{false, true}) {
            for (String contentType : new String[]{MediaType.APPLICATION_JSON, MediaType.APPLICATION_JSON_STREAM}) {
                for (boolean chunked : new boolean[]{false, true}) {
                    cases.add(Arguments.of(batch, contentType, chunked));
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "batch={0}, {1}, chunked={2}")
    @MethodSource("cases")
    void anElementThatDoesNotDecodeIsABadRequest(boolean batch, String contentType, boolean chunked) throws Exception {
        boolean array = contentType.equals(MediaType.APPLICATION_JSON);
        String body = array ? "[{\"name\":\"a\"},[1]]" : "{\"name\":\"a\"}\n[1]\n";
        try (ApplicationContext ctx = run(batch)) {
            EmbeddedServer server = ctx.getBean(EmbeddedServer.class).start();
            for (String path : new String[]{"/decode/elements", "/decode/publisher", "/decode/flux"}) {
                java.net.http.HttpResponse<String> response = post(server, path, body, contentType, chunked);
                assertEquals(400, response.statusCode(), path + ": " + response.body());
                assertTrue(response.body().contains(CheckedExceptionJsonMapper.MESSAGE), path + ": " + response.body());
            }
            if (array) {
                // a whole body that does not decode, for comparison
                java.net.http.HttpResponse<String> whole = post(server, "/decode/whole", body, contentType, chunked);
                assertEquals(400, whole.statusCode(), whole.body());
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {MediaType.APPLICATION_JSON, MediaType.APPLICATION_JSON_STREAM})
    void anElementThatDoesNotDecodeInABatchIsABadRequest(String contentType) throws Exception {
        // both values are sent in one write, which the server usually reads as one piece and
        // decodes as one batch; a piece split by the network is read value by value, which is a
        // bad request too
        boolean array = contentType.equals(MediaType.APPLICATION_JSON);
        String body = array ? "[{\"name\":\"a\"},[1]]" : "{\"name\":\"a\"}\n[1]\n";
        try (ApplicationContext ctx = run(true)) {
            EmbeddedServer server = ctx.getBean(EmbeddedServer.class).start();
            for (String path : new String[]{"/decode/elements", "/decode/publisher", "/decode/flux"}) {
                String response = postInOnePiece(server, path, body, contentType);
                assertTrue(response.startsWith("HTTP/1.1 400 "), path + ": " + response);
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {MediaType.APPLICATION_JSON, MediaType.APPLICATION_JSON_STREAM})
    void aBatchFailsWithTheCheckedExceptionOfTheMapper(String contentType) throws IOException {
        // both values in one piece are decoded as one batch: the second value fails in the batch
        // reader, with the checked exception of the mapper in a CodecException, which the server
        // answers with 400. Each content type is read by the handler the server selects for it.
        boolean array = contentType.equals(MediaType.APPLICATION_JSON);
        String body = array ? "[{\"name\":\"a\"},[1]]" : "{\"name\":\"a\"}\n[1]\n";
        JsonMapper mapper = new CheckedExceptionJsonMapper(new JacksonDatabindMapper(), true);
        ChunkedMessageBodyReader<Item> handler = array ? new JsonMessageHandler<>(mapper) : new JsonStreamMessageHandler<>(mapper);
        try (PieceReader<Item> reader = handler.openPieceReader(Argument.of(Item.class), MediaType.of(contentType), new SimpleHttpHeaders(), Long.MAX_VALUE)) {
            reader.read(ReadBufferFactory.getJdkFactory().adapt(body.getBytes(StandardCharsets.UTF_8)));
            reader.complete();
            assertEquals(new Item("a"), reader.poll());
            CodecException failure = assertThrows(CodecException.class, reader::poll);
            IOException checked = assertInstanceOf(IOException.class, failure.getCause());
            assertTrue(checked.getMessage().startsWith(CheckedExceptionJsonMapper.BATCH_MESSAGE), checked.getMessage());
        }
    }

    @ParameterizedTest(name = "batch={0}, {1}, chunked={2}")
    @MethodSource("cases")
    void elementsThatDecodeAreRead(boolean batch, String contentType, boolean chunked) throws Exception {
        boolean array = contentType.equals(MediaType.APPLICATION_JSON);
        String body = array ? "[{\"name\":\"a\"},{\"name\":\"b\"}]" : "{\"name\":\"a\"}\n{\"name\":\"b\"}\n";
        try (ApplicationContext ctx = run(batch)) {
            EmbeddedServer server = ctx.getBean(EmbeddedServer.class).start();
            for (String path : new String[]{"/decode/elements", "/decode/publisher", "/decode/flux"}) {
                java.net.http.HttpResponse<String> response = post(server, path, body, contentType, chunked);
                assertEquals(200, response.statusCode(), path + ": " + response.body());
                assertEquals("[a, b]", response.body(), path);
            }
        }
    }

    @ParameterizedTest(name = "batch={0}, {1}, chunked={2}")
    @MethodSource("cases")
    void aFailureOfTheBodyKeepsItsStatus(boolean batch, String contentType, boolean chunked) throws Exception {
        // the body fails, not the decoding of an element: an element over the limit of the bytes
        // of an element is refused before it is decoded, as content that is too large
        boolean array = contentType.equals(MediaType.APPLICATION_JSON);
        String large = "{\"name\":\"" + "x".repeat(2 * LIMIT) + "\"}";
        String body = array ? "[{\"name\":\"a\"}," + large + "]" : "{\"name\":\"a\"}\n" + large + "\n";
        try (ApplicationContext ctx = run(batch)) {
            EmbeddedServer server = ctx.getBean(EmbeddedServer.class).start();
            for (String path : new String[]{"/decode/elements", "/decode/publisher", "/decode/flux"}) {
                java.net.http.HttpResponse<String> response = post(server, path, body, contentType, chunked);
                assertEquals(413, response.statusCode(), path + ": " + response.body());
            }
        }
    }

    @ParameterizedTest(name = "batch={0}, {1}, chunked={2}")
    @MethodSource("cases")
    void aFailureOfTheRouteKeepsItsStatus(boolean batch, String contentType, boolean chunked) throws Exception {
        // a CodecException of the route itself, not of the decoding of the body, is not the
        // client's fault
        boolean array = contentType.equals(MediaType.APPLICATION_JSON);
        String body = array ? "[{\"name\":\"a\"}]" : "{\"name\":\"a\"}\n";
        try (ApplicationContext ctx = run(batch)) {
            EmbeddedServer server = ctx.getBean(EmbeddedServer.class).start();
            java.net.http.HttpResponse<String> response = post(server, "/decode/route-codec-failure", body, contentType, chunked);
            assertEquals(500, response.statusCode(), response.body());
        }
    }

    /**
     * Post the request, the headers and the whole body, in one write and read the response.
     */
    private static String postInOnePiece(EmbeddedServer server, String path, String body, String contentType) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            socket.setSoTimeout(10_000);
            socket.setTcpNoDelay(true);
            ByteArrayOutputStream request = new ByteArrayOutputStream();
            request.write(("POST " + path + " HTTP/1.1\r\nHost: localhost\r\nContent-Type: " + contentType
                + "\r\nConnection: close\r\nContent-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            request.write(bytes);
            OutputStream out = socket.getOutputStream();
            out.write(request.toByteArray());
            out.flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static java.net.http.HttpResponse<String> post(EmbeddedServer server, String path, String body, String contentType, boolean chunked) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        HttpRequest.BodyPublisher publisher = chunked
            // an unknown length: the body is sent chunked
            ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
            : HttpRequest.BodyPublishers.ofByteArray(bytes);
        try (HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(server.getURL() + path))
                .header("Content-Type", contentType)
                .POST(publisher)
                .build();
            return client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
        }
    }

    private static ApplicationContext run(boolean batch) {
        return ApplicationContext.run(Map.of("spec.name", SPEC_NAME, "micronaut.server.port", -1,
            "micronaut.server.max-request-buffer-size", LIMIT, "checked-mapper.batch", batch));
    }

    @Introspected
    record Item(String name) {
    }

    @Controller("/decode")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class DecodeController {
        @Post(uri = "/elements", consumes = {MediaType.APPLICATION_JSON, MediaType.APPLICATION_JSON_STREAM})
        CompletionStage<HttpResponse<String>> elements(AsyncRequestBody body) {
            List<String> names = new ArrayList<>();
            return body.elements(Item.class)
                .forEach(item -> {
                    names.add(item.name());
                    return CompletableFuture.completedStage(null);
                })
                .thenApply(ignored -> HttpResponse.ok(names.toString()).contentType(MediaType.TEXT_PLAIN_TYPE));
        }

        @Post(uri = "/flux", consumes = {MediaType.APPLICATION_JSON, MediaType.APPLICATION_JSON_STREAM})
        Mono<HttpResponse<String>> flux(@Body Flux<Item> items) {
            return items
                .map(Item::name)
                .collectList()
                .map(names -> HttpResponse.ok(names.toString()).contentType(MediaType.TEXT_PLAIN_TYPE));
        }

        @Post(uri = "/publisher", consumes = {MediaType.APPLICATION_JSON, MediaType.APPLICATION_JSON_STREAM})
        CompletionStage<HttpResponse<String>> publisher(@Body Publisher<Item> items) {
            return Flux.from(items)
                .map(Item::name)
                .collectList()
                .<HttpResponse<String>>map(names -> HttpResponse.ok(names.toString()).contentType(MediaType.TEXT_PLAIN_TYPE))
                .toFuture();
        }

        @Post(uri = "/whole", consumes = MediaType.APPLICATION_JSON)
        HttpResponse<String> whole(@Body List<Item> items) {
            return HttpResponse.ok(items.toString()).contentType(MediaType.TEXT_PLAIN_TYPE);
        }

        @Post(uri = "/route-codec-failure", consumes = {MediaType.APPLICATION_JSON, MediaType.APPLICATION_JSON_STREAM})
        CompletionStage<HttpResponse<String>> routeCodecFailure(AsyncRequestBody body) {
            return body.elements(Item.class)
                .forEach(item -> CompletableFuture.completedStage(null))
                .thenApply(ignored -> {
                    throw new CodecException("The route failed to encode something of its own");
                });
        }
    }

    /**
     * A mapper that fails to decode with a checked {@link IOException}, as Micronaut
     * Serialization does, rather than with the unchecked exceptions of Jackson 3.
     */
    @Singleton
    @Replaces(JacksonDatabindMapper.class)
    @Requires(property = "spec.name", value = SPEC_NAME)
    static final class CheckedExceptionJsonMapper implements JsonMapper {

        static final String MESSAGE = "checked decoding failure";
        static final String BATCH_MESSAGE = MESSAGE + " in a batch";

        private final JsonMapper delegate;
        private final boolean batch;

        @Inject
        CheckedExceptionJsonMapper(ObjectMapper objectMapper, @Value("${checked-mapper.batch:false}") boolean batch) {
            this(new JacksonDatabindMapper(objectMapper), batch);
        }

        CheckedExceptionJsonMapper(JsonMapper delegate, boolean batch) {
            this.delegate = delegate;
            this.batch = batch;
        }

        private static IOException checked(RuntimeException e) {
            return new IOException(MESSAGE + ": " + e.getMessage(), e);
        }

        private static IOException checkedInBatch(RuntimeException e) {
            return new IOException(BATCH_MESSAGE + ": " + e.getMessage(), e);
        }

        @Override
        public JsonMapper createSpecific(Argument<?> type) {
            return new CheckedExceptionJsonMapper(delegate.createSpecific(type), batch);
        }

        @Override
        public <T> @Nullable T readValueFromTree(JsonNode tree, Argument<T> type) throws IOException {
            try {
                return delegate.readValueFromTree(tree, type);
            } catch (RuntimeException e) {
                throw checked(e);
            }
        }

        @Override
        public <T> @Nullable T readValue(InputStream inputStream, Argument<T> type) throws IOException {
            try {
                return delegate.readValue(inputStream, type);
            } catch (RuntimeException e) {
                throw checked(e);
            }
        }

        @Override
        public <T> @Nullable T readValue(byte[] byteArray, Argument<T> type) throws IOException {
            try {
                return delegate.readValue(byteArray, type);
            } catch (RuntimeException e) {
                throw checked(e);
            }
        }

        @Override
        public <T> @Nullable T readValue(ReadBuffer readBuffer, Argument<T> type) throws IOException {
            try {
                return delegate.readValue(readBuffer, type);
            } catch (RuntimeException e) {
                throw checked(e);
            }
        }

        @Override
        public <T> @Nullable T readValue(String string, Argument<T> type) throws IOException {
            try {
                return delegate.readValue(string, type);
            } catch (RuntimeException e) {
                throw checked(e);
            }
        }

        @Override
        public boolean supportsBatchReading() {
            return batch && delegate.supportsBatchReading();
        }

        @Override
        public <T> JsonValueBatchReader<T> createBatchReader(byte[] bytes, int offset, int length, boolean arrayElements, boolean enclosed, Argument<T> type) throws IOException {
            JsonValueBatchReader<T> reader;
            try {
                reader = delegate.createBatchReader(bytes, offset, length, arrayElements, enclosed, type);
            } catch (RuntimeException e) {
                throw checked(e);
            }
            return new JsonValueBatchReader<>() {
                @Override
                public boolean hasNext() throws IOException {
                    try {
                        return reader.hasNext();
                    } catch (RuntimeException e) {
                        throw checked(e);
                    }
                }

                @Override
                public @Nullable T next() throws IOException {
                    try {
                        return reader.next();
                    } catch (RuntimeException e) {
                        throw checkedInBatch(e);
                    }
                }

                @Override
                public void skip() throws IOException {
                    try {
                        reader.skip();
                    } catch (RuntimeException e) {
                        throw checked(e);
                    }
                }

                @Override
                public void close() {
                    reader.close();
                }
            };
        }

        @Override
        public JsonNode writeValueToTree(@Nullable Object value) throws IOException {
            return delegate.writeValueToTree(value);
        }

        @Override
        public <T> JsonNode writeValueToTree(Argument<T> type, @Nullable T value) throws IOException {
            return delegate.writeValueToTree(type, value);
        }

        @Override
        public void writeValue(OutputStream outputStream, @Nullable Object object) throws IOException {
            delegate.writeValue(outputStream, object);
        }

        @Override
        public <T> void writeValue(OutputStream outputStream, Argument<T> type, @Nullable T object) throws IOException {
            delegate.writeValue(outputStream, type, object);
        }

        @Override
        public byte[] writeValueAsBytes(@Nullable Object object) throws IOException {
            return delegate.writeValueAsBytes(object);
        }

        @Override
        public <T> byte[] writeValueAsBytes(Argument<T> type, @Nullable T object) throws IOException {
            return delegate.writeValueAsBytes(type, object);
        }

        @Override
        public JsonMapper cloneWithFeatures(JsonFeatures features) {
            return new CheckedExceptionJsonMapper(delegate.cloneWithFeatures(features), batch);
        }

        @Override
        public Optional<JsonFeatures> detectFeatures(AnnotationMetadata annotations) {
            return delegate.detectFeatures(annotations);
        }

        @Override
        public JsonMapper cloneWithViewClass(Class<?> viewClass) {
            return new CheckedExceptionJsonMapper(delegate.cloneWithViewClass(viewClass), batch);
        }

        @Override
        public JsonStreamConfig getStreamConfig() {
            return delegate.getStreamConfig();
        }
    }
}
