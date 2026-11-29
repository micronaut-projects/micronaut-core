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

import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.exceptions.HttpStatusException;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A failure to concatenate the pieces of a streamed body is answered by the streaming error
 * handling, whether the first piece is written at once or later.
 */
class ResponseLifecycleConcatenationErrorTest {

    private static ByteBodyHttpResponse<?> encode(Publisher<String> body) throws Exception {
        // anonymous: JUnit discovery would reflect over a nested class, and ResponseLifecycle
        // references optional JSON types
        ResponseLifecycle lifecycle = new ResponseLifecycle(null, ResponseLifecycleWriteErrorTest.REGISTRY, ConversionService.SHARED, ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE)) {
            @Override
            protected Executor ioExecutor() {
                return Runnable::run;
            }

            @Override
            protected CloseableByteBody concatenate(Publisher<ByteBody> items) {
                Flux.from(items).subscribe(piece -> {
                    if (piece instanceof CloseableByteBody closeable) {
                        closeable.close();
                    }
                });
                throw new HttpStatusException(HttpStatus.I_AM_A_TEAPOT, "concatenation failed");
            }
        };
        CompletableFuture<ByteBodyHttpResponse<?>> future = new CompletableFuture<>();
        HttpResponse<?> response = HttpResponse.ok(body).contentType(MediaType.TEXT_PLAIN_TYPE);
        lifecycle.encodeHttpResponseSafe(HttpRequest.GET("/"), response, e -> ExecutionFlow.just(HttpResponse.serverError("write error handler")))
            .onComplete((v, e) -> {
                if (e == null) {
                    future.complete(v);
                } else {
                    future.completeExceptionally(e);
                }
            });
        return future.get(10, TimeUnit.SECONDS);
    }

    private static void assertHandledAsStreamingError(Publisher<String> body) throws Exception {
        try (ByteBodyHttpResponse<?> response = encode(body)) {
            assertEquals(HttpStatus.I_AM_A_TEAPOT.getCode(), response.code());
            assertEquals("concatenation failed", new String(response.byteBody().buffer().get().toByteArray(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void aFailureAfterPiecesWrittenAtOnce() throws Exception {
        assertHandledAsStreamingError(Flux.just("a", "b"));
    }

    @Test
    void aFailureAfterPiecesWrittenLater() throws Exception {
        assertHandledAsStreamingError(Flux.just("a", "b").delayElements(Duration.ofMillis(5)));
    }
}
