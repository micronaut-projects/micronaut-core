/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.http.body.stream;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.body.CloseableAvailableByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.InternalByteBody;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

/**
 * A body with the bytes of another body and the given trailers. The trailers need the chunked
 * transfer coding on HTTP/1, so this body has no {@link #expectedLength() expected length} even
 * when the bytes have one.
 *
 * @author Denis Stepanov
 * @since 5.3.0
 */
@Internal
public final class TrailingByteBody extends InternalByteBody implements CloseableByteBody {
    private static final Logger LOG = LoggerFactory.getLogger(TrailingByteBody.class);

    private final CloseableByteBody delegate;
    private final CompletionStage<HttpHeaders> trailers;

    /**
     * @param delegate The bytes
     * @param trailers The trailers
     */
    public TrailingByteBody(CloseableByteBody delegate, CompletionStage<HttpHeaders> trailers) {
        this.delegate = delegate;
        this.trailers = trailers;
    }

    @Override
    public CloseableByteBody split(SplitBackpressureMode backpressureMode) {
        return new TrailingByteBody(delegate.split(backpressureMode), trailers);
    }

    @Override
    public CloseableByteBody allowDiscard() {
        delegate.allowDiscard();
        return this;
    }

    @Override
    public OptionalLong expectedLength() {
        return OptionalLong.empty();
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
    public Publisher<ReadBuffer> toReadBufferPublisher() {
        return delegate.toReadBufferPublisher();
    }

    @Override
    public Publisher<ReadBuffer> toUnbufferedReadBufferPublisher() {
        return InternalByteBody.toUnbufferedReadBufferPublisher(delegate);
    }

    @Override
    public ExecutionFlow<? extends CloseableAvailableByteBody> bufferFlow() {
        // the buffered body is complete once the trailers are, like a streaming body that
        // completes with these trailers, see BaseSharedBuffer#complete(CompletionStage)
        return InternalByteBody.bufferFlow(delegate).flatMap(this::awaitTrailers);
    }

    private ExecutionFlow<CloseableAvailableByteBody> awaitTrailers(CloseableAvailableByteBody buffered) {
        CompletableFuture<HttpHeaders> future = trailers.toCompletableFuture();
        if (future.isDone() && !future.isCompletedExceptionally()) {
            try {
                return ExecutionFlow.just(AvailableByteArrayBody.withTrailers(buffered, trailers));
            } catch (Throwable e) {
                // an Error must fail the buffer too: nothing else completes it
                return ExecutionFlow.error(closeAfterFailure(buffered, e));
            }
        }
        DelayedExecutionFlow<CloseableAvailableByteBody> result = DelayedExecutionFlow.create();
        future.whenComplete((headers, failure) -> {
            if (failure != null) {
                Throwable cause = failure instanceof CompletionException ce && ce.getCause() != null ? ce.getCause() : failure;
                result.completeExceptionally(closeAfterFailure(buffered, cause));
            } else if (result.isCancelled()) {
                // the result is no longer wanted: nobody takes the bytes
                closeUnwanted(buffered);
            } else {
                CloseableAvailableByteBody withTrailers;
                try {
                    withTrailers = AvailableByteArrayBody.withTrailers(buffered, trailers);
                } catch (Throwable e) {
                    // e.g. a custom buffered body that fails to hand over its bytes, or with an Error:
                    // the result must complete in every case, or the caller waits forever
                    result.completeExceptionally(closeAfterFailure(buffered, e));
                    return;
                }
                result.complete(withTrailers);
            }
        });
        return result;
    }

    /**
     * Close a buffered body that the buffer fails with the given failure. A failure of the close
     * must not prevent the buffer from completing: it is added to the given failure as suppressed.
     *
     * @param buffered The buffered body
     * @param failure  The failure the buffer completes with
     * @return The given failure
     */
    private static Throwable closeAfterFailure(CloseableAvailableByteBody buffered, Throwable failure) {
        try {
            buffered.close();
        } catch (Throwable closeFailure) {
            // the same instance cannot suppress itself; an Error is a close failure too and must not
            // stop the buffer from completing
            if (closeFailure != failure) {
                failure.addSuppressed(closeFailure);
            }
        }
        return failure;
    }

    /**
     * Close a buffered body that nobody takes because the buffer was cancelled.
     *
     * @param buffered The buffered body
     */
    private static void closeUnwanted(CloseableAvailableByteBody buffered) {
        try {
            buffered.close();
        } catch (Throwable closeFailure) {
            LOG.debug("Failed to close a buffered body whose buffer was cancelled", closeFailure);
        }
    }

    @Override
    public CloseableByteBody move() {
        return new TrailingByteBody(delegate.move(), trailers);
    }

    @Override
    public CompletionStage<HttpHeaders> trailers() {
        return trailers;
    }

    @Override
    public void touch() {
        delegate.touch();
    }

    @Override
    public void close() {
        delegate.close();
    }
}
