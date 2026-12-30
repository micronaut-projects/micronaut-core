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
package io.micronaut.http.server;

import io.micronaut.context.ApplicationContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.MutableHeaders;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.bind.RequestBinderRegistry;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableAvailableByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.body.PieceWriter;
import io.micronaut.http.body.ResponseBodyWriter;
import io.micronaut.http.codec.CodecException;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.server.binding.RequestArgumentSatisfier;
import io.micronaut.http.server.exceptions.response.ErrorResponseProcessor;
import io.micronaut.inject.MethodReference;
import io.micronaut.scheduling.executor.ExecutorSelector;
import io.micronaut.scheduling.executor.ThreadSelection;
import io.micronaut.web.router.DefaultRouter;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A failure to concatenate the pieces of a streamed body is answered by the write error handler,
 * or without one by the streaming error handling, whether the first piece is written at once or
 * later, and whatever the type of the failure. The pieces the concatenation did not take are closed, and the body is cancelled.
 */
class ResponseLifecycleConcatenationErrorTest {

    /**
     * The body of the default error response, which the error response processor writes: the
     * write error handler answers with another one.
     */
    private static final String DEFAULT_ERROR = "default error";
    private static final String WRITE_ERROR_HANDLER = "write error handler";

    private static ApplicationContext beanContext;
    private static RouteExecutor routeExecutor;

    enum Failure {
        /**
         * The concatenation subscribes, closes the pieces and fails.
         */
        AFTER_SUBSCRIBING,
        /**
         * The concatenation fails with an exception before it subscribes.
         */
        BEFORE_SUBSCRIBING,
        /**
         * The concatenation fails with an error before it subscribes.
         */
        ERROR_BEFORE_SUBSCRIBING
    }

    @BeforeAll
    static void start() {
        beanContext = ApplicationContext.run();
        ErrorResponseProcessor<?> errorResponseProcessor = (errorContext, baseResponse) -> {
            @SuppressWarnings("unchecked")
            MutableHttpResponse<Object> response = (MutableHttpResponse<Object>) baseResponse;
            response.body(DEFAULT_ERROR);
            return response.contentType(MediaType.TEXT_PLAIN_TYPE);
        };
        routeExecutor = new RouteExecutor(
            new DefaultRouter(),
            beanContext,
            new RequestArgumentSatisfier((RequestBinderRegistry) null),
            new HttpServerConfiguration(),
            errorResponseProcessor,
            new ExecutorSelector() {
                @Override
                public Optional<ExecutorService> select(@Nullable MethodReference<?, ?> method, ThreadSelection threadSelection) {
                    return Optional.empty();
                }

                @Override
                public Optional<ExecutorService> select(String name) {
                    return Optional.empty();
                }
            });
    }

    @AfterAll
    static void stop() {
        beanContext.close();
    }

    static Stream<Arguments> cases() {
        return Stream.of(Failure.values()).flatMap(failure -> Stream.of(false, true).flatMap(later ->
            Stream.of(Arguments.of(failure, later, false), Arguments.of(failure, later, true))));
    }

    @ParameterizedTest(name = "{0}, written later: {1}, write error handler: {2}")
    @MethodSource("cases")
    void theFailureIsAnsweredAndThePiecesAreReleased(Failure failure, boolean later, boolean handler) throws Exception {
        List<TrackedPiece> pieces = new CopyOnWriteArrayList<>();
        AtomicBoolean bodyCancelled = new AtomicBoolean();
        // the first item is written, the second waits for demand: the body is cancelled unless it
        // is consumed
        CompletableFuture<Void> release = later ? new CompletableFuture<>() : null;
        Flux<String> body = body(release).doOnCancel(() -> bodyCancelled.set(true));
        CompletableFuture<Void> concatenationDone = new CompletableFuture<>();

        try (ByteBodyHttpResponse<?> response = encode(body, release, failure, pieces, concatenationDone, new CopyOnWriteArrayList<>(), false, handler)) {
            String text = new String(response.byteBody().buffer().get().toByteArray(), StandardCharsets.UTF_8);
            if (handler) {
                assertEquals(HttpStatus.INTERNAL_SERVER_ERROR.getCode(), response.code());
                assertEquals(WRITE_ERROR_HANDLER, text);
            } else if (failure == Failure.ERROR_BEFORE_SUBSCRIBING) {
                // the default error response of the streaming error handling
                assertEquals(HttpStatus.INTERNAL_SERVER_ERROR.getCode(), response.code());
                assertEquals(DEFAULT_ERROR, text);
            } else {
                assertEquals(HttpStatus.I_AM_A_TEAPOT.getCode(), response.code());
                assertEquals("concatenation failed", text);
            }
        }
        if (failure == Failure.AFTER_SUBSCRIBING) {
            // the error response may complete while the pieces are still delivered to the
            // concatenation that subscribed: it consumes both once it is done
            concatenationDone.get(10, TimeUnit.SECONDS);
            assertEquals(2, pieces.size());
        }
        assertFalse(pieces.isEmpty(), "no piece was written");
        for (TrackedPiece piece : pieces) {
            assertTrue(piece.closed, "a piece was not closed");
        }
        if (failure != Failure.AFTER_SUBSCRIBING) {
            // a concatenation that subscribed owns the pieces, and consumed them here
            assertTrue(bodyCancelled.get(), "the body was not cancelled");
        }
    }

    @ParameterizedTest(name = "written later: {0}")
    @ValueSource(booleans = {false, true})
    void aFailureToEncodeEveryErrorResponseFailsTheFlow(boolean later) throws Exception {
        CompletableFuture<Void> release = later ? new CompletableFuture<>() : null;
        List<String> errorBodies = new CopyOnWriteArrayList<>();
        try (ByteBodyHttpResponse<?> response = encode(body(release), release, Failure.BEFORE_SUBSCRIBING, new CopyOnWriteArrayList<>(), new CompletableFuture<>(), errorBodies, true, false)) {
            throw new AssertionError("answered " + response.code());
        } catch (ExecutionException e) {
            assertEquals("cannot write " + DEFAULT_ERROR, e.getCause().getMessage());
        }
        // the streaming error response once, then its fallback, then the fallback of the whole
        // response: the failure of a fallback is not answered as a streaming error again
        assertEquals(List.of("concatenation failed", DEFAULT_ERROR, DEFAULT_ERROR), errorBodies);
    }

    /**
     * The items of a streamed body.
     *
     * @param release Releases the items once completed, or {@code null} to emit them at once
     * @return The body
     */
    private static Flux<String> body(@Nullable CompletableFuture<Void> release) {
        Flux<String> items = Flux.just("a", "b");
        return release == null ? items : Mono.fromFuture(release).thenMany(items);
    }

    /**
     * Encode a streamed body whose concatenation fails.
     *
     * @param body              The body
     * @param release           Releases the items of the body once the encoding waits for the
     *                          first of them, or {@code null} if they are emitted at once
     * @param failure           How the concatenation fails
     * @param pieces            Receives the pieces written
     * @param concatenationDone Completed once a concatenation that subscribed is done
     * @param errorBodies       Receives the bodies of the error responses that are written
     * @param failErrorBodies   Whether writing the bodies of the error responses fails
     * @param handler           Whether there is a write error handler
     * @return The response
     */
    private static ByteBodyHttpResponse<?> encode(Publisher<String> body,
                                                  @Nullable CompletableFuture<Void> release,
                                                  Failure failure,
                                                  List<TrackedPiece> pieces,
                                                  CompletableFuture<Void> concatenationDone,
                                                  List<String> errorBodies,
                                                  boolean failErrorBodies,
                                                  boolean handler) throws Exception {
        // anonymous: JUnit discovery would reflect over a nested class, and ResponseLifecycle
        // references optional JSON types
        ResponseLifecycle lifecycle = new ResponseLifecycle(routeExecutor, ResponseLifecycleWriteErrorTest.REGISTRY, ConversionService.SHARED, ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE)) {
            @Override
            protected Executor ioExecutor() {
                return Runnable::run;
            }

            @Override
            protected <T> ResponseBodyWriter<T> wrap(MessageBodyWriter<T> messageBodyWriter) {
                return new TrackingWriter<>(super.wrap(messageBodyWriter), pieces, errorBodies, failErrorBodies);
            }

            @Override
            protected CloseableByteBody concatenate(Publisher<ByteBody> items) {
                switch (failure) {
                    case AFTER_SUBSCRIBING -> {
                        Flux.from(items).subscribe(piece -> {
                            if (piece instanceof CloseableByteBody closeable) {
                                closeable.close();
                            }
                        }, concatenationDone::completeExceptionally, () -> concatenationDone.complete(null));
                        throw new HttpStatusException(HttpStatus.I_AM_A_TEAPOT, "concatenation failed");
                    }
                    case BEFORE_SUBSCRIBING -> throw new HttpStatusException(HttpStatus.I_AM_A_TEAPOT, "concatenation failed");
                    default -> throw new AssertionError("concatenation failed");
                }
            }
        };
        CompletableFuture<ByteBodyHttpResponse<?>> future = new CompletableFuture<>();
        HttpResponse<?> response = HttpResponse.ok(body).contentType(MediaType.TEXT_PLAIN_TYPE);
        ExecutionFlow<? extends ByteBodyHttpResponse<?>> flow = handler
            ? lifecycle.encodeHttpResponseSafe(HttpRequest.GET("/"), response, e -> ExecutionFlow.just(HttpResponse.serverError(WRITE_ERROR_HANDLER)))
            : lifecycle.encodeHttpResponseSafe(HttpRequest.GET("/"), response);
        if (release != null) {
            // the first piece arrives only once the encoding waits for it: the delayed path
            assertNull(flow.tryComplete(), "the encoding did not wait for the first piece");
            release.complete(null);
        }
        flow.onComplete((v, e) -> {
            if (e == null) {
                future.complete(v);
            } else {
                future.completeExceptionally(e);
            }
        });
        return future.get(10, TimeUnit.SECONDS);
    }

    /**
     * Records the pieces written in a stream, and the bodies of the error responses, which it may
     * fail to write.
     */
    private record TrackingWriter<T>(ResponseBodyWriter<T> delegate,
                                     List<TrackedPiece> pieces,
                                     List<String> errorBodies,
                                     boolean failErrorBodies) implements ResponseBodyWriter<T> {
        @Override
        public void writeTo(Argument<T> type, MediaType mediaType, T object, MutableHeaders outgoingHeaders, java.io.OutputStream outputStream) throws CodecException {
            delegate.writeTo(type, mediaType, object, outgoingHeaders, outputStream);
        }

        @Override
        public CloseableByteBody writePiece(ByteBodyFactory bodyFactory, HttpRequest<?> request, HttpResponse<?> response, Argument<T> type, MediaType mediaType, T object) throws CodecException {
            if (object instanceof String text && (text.equals("concatenation failed") || text.equals(DEFAULT_ERROR))) {
                errorBodies.add(text);
                if (failErrorBodies) {
                    throw new CodecException("cannot write " + text);
                }
            }
            return delegate.writePiece(bodyFactory, request, response, type, mediaType, object);
        }

        @Override
        public PieceWriter<T> openPieceWriter(ByteBodyFactory bodyFactory, HttpRequest<?> request, HttpResponse<?> response, Argument<T> type, MediaType mediaType) throws CodecException {
            PieceWriter<T> writer = delegate.openPieceWriter(bodyFactory, request, response, type, mediaType);
            return new PieceWriter<>() {
                @Override
                public CloseableByteBody writePiece(@Nullable ReadBuffer separator, T object) throws CodecException {
                    TrackedPiece piece = new TrackedPiece(writer.writePiece(separator, object));
                    pieces.add(piece);
                    return piece;
                }

                @Override
                public void close() {
                    writer.close();
                }
            };
        }
    }

    /**
     * A piece that records whether it was closed.
     */
    private static final class TrackedPiece implements CloseableByteBody {
        private final CloseableByteBody delegate;
        private volatile boolean closed;

        TrackedPiece(CloseableByteBody delegate) {
            this.delegate = delegate;
        }

        @Override
        public CloseableByteBody split(SplitBackpressureMode backpressureMode) {
            return delegate.split(backpressureMode);
        }

        @Override
        public OptionalLong expectedLength() {
            return delegate.expectedLength();
        }

        @Override
        public InputStream toInputStream() {
            return delegate.toInputStream();
        }

        @Override
        public Publisher<byte[]> toByteArrayPublisher() {
            return delegate.toByteArrayPublisher();
        }

        @Override
        public CompletableFuture<? extends CloseableAvailableByteBody> buffer() {
            return delegate.buffer();
        }

        @Override
        public CloseableByteBody move() {
            return this;
        }

        @Override
        public void close() {
            closed = true;
            delegate.close();
        }
    }
}
