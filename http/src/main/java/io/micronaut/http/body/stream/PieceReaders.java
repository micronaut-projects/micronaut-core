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
package io.micronaut.http.body.stream;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.io.buffer.ReferenceCounted;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.Headers;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.ChunkedMessageBodyReader;
import io.micronaut.http.body.PieceReader;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * {@link PieceReader} support: the publisher of the elements a piece reader reads, the piece
 * reader of a chunked reader that only reads a publisher, and the reader of one element per
 * piece.
 *
 * @author Denis Stepanov
 * @since 5.3.0
 */
@Internal
public final class PieceReaders {

    private PieceReaders() {
    }

    /**
     * The elements a piece reader reads from the pieces of a body, as a publisher without
     * Reactor: an element is decoded when it is requested.
     *
     * @param input  The pieces of the body
     * @param reader The reader of the pieces, which the publisher takes over
     * @param <T>    The type of an element
     * @return The publisher of the elements, for one subscriber
     */
    public static <T> Publisher<T> publisher(Publisher<ReadBuffer> input, PieceReader<T> reader) {
        return new PieceReaderPublisher<>(input, Function.identity(), ReadBuffer::close, reader);
    }

    /**
     * The elements a piece reader reads from the buffers of a body, as a publisher without
     * Reactor.
     *
     * @param input   The buffers of the body
     * @param reader  The reader of the pieces, which the publisher takes over
     * @param adapter The read buffer of a buffer, which takes it over
     * @param <T>     The type of an element
     * @return The publisher of the elements, for one subscriber
     */
    public static <T> Publisher<T> publisherOfBuffers(Publisher<ByteBuffer<?>> input,
                                                      PieceReader<T> reader,
                                                      Function<ByteBuffer<?>, ReadBuffer> adapter) {
        return new PieceReaderPublisher<>(input, adapter, PieceReaders::release, reader);
    }

    /**
     * The elements a piece reader reads from the buffers of a body, as a publisher without
     * Reactor.
     *
     * @param input          The buffers of the body
     * @param reader         The reader of the pieces, which the publisher takes over
     * @param adapter        The read buffer of a buffer, which takes it over
     * @param foreignDiscard Releases an object that a Reactor input discards and that is
     *                       neither a {@link ReadBuffer} nor a Micronaut
     *                       {@link ReferenceCounted}, e.g. a Netty buffer
     * @param <T>            The type of an element
     * @return The publisher of the elements, for one subscriber
     */
    public static <T> Publisher<T> publisherOfBuffers(Publisher<ByteBuffer<?>> input,
                                                      PieceReader<T> reader,
                                                      Function<ByteBuffer<?>, ReadBuffer> adapter,
                                                      Consumer<Object> foreignDiscard) {
        return new PieceReaderPublisher<>(input, adapter, PieceReaders::release, reader, foreignDiscard);
    }

    /**
     * Map the failures of the reader of elements, e.g. a failure to decode an element, before
     * they are signalled. The elements of a piece reader, see {@link #publisher} and
     * {@link #publisherOfBuffers}, are mapped as the failure is signalled, without an operator on
     * the path of the elements, and the failures of their input are signalled as they are. The
     * elements of another publisher, which does not tell the failures of its reader from those of
     * its input, have every failure mapped.
     *
     * @param elements The elements, not subscribed to yet
     * @param mapper   The mapper of a failure
     * @param <T>      The type of an element
     * @return The elements with the failures of their reader mapped
     * @since 5.3.1
     */
    public static <T> Publisher<T> mapReaderFailures(Publisher<T> elements, Function<Throwable, Throwable> mapper) {
        if (elements instanceof PieceReaderPublisher<?, T> pieces && pieces.mapReaderFailures(mapper)) {
            return pieces;
        }
        return Flux.from(elements).onErrorMap(mapper);
    }

    /**
     * The read buffer of a buffer of the JDK factory: the bytes are copied unless the buffer is
     * backed by a NIO buffer.
     *
     * @param buffer The buffer, which the read buffer takes over
     * @return The read buffer
     */
    public static ReadBuffer adapt(ByteBuffer<?> buffer) {
        return ReadBufferFactory.getJdkFactory().adapt(buffer);
    }

    /**
     * The piece reader of a chunked reader: its own, or one over its publisher, which must emit
     * while it is fed.
     *
     * @param reader         The chunked reader
     * @param type           The type of an element
     * @param mediaType      The media type
     * @param headers        The headers
     * @param maxElementSize The maximum number of bytes of an element
     * @param <T>            The type of an element
     * @return The piece reader
     */
    public static <T> PieceReader<T> open(ChunkedMessageBodyReader<T> reader,
                                          Argument<T> type,
                                          @Nullable MediaType mediaType,
                                          Headers headers,
                                          long maxElementSize) {
        @Nullable PieceReader<T> own = reader.openPieceReader(type, mediaType, headers, maxElementSize);
        if (own != null) {
            return own;
        }
        return new PublisherPieceReader<>(reader.getClass().getName(), input -> reader.readChunked(type, mediaType, headers, input, maxElementSize));
    }

    /**
     * A reader of one element per piece, decoded when it is polled.
     *
     * @param reader Decodes the buffer of a piece, which it takes over
     * @param <T>    The type of an element
     * @return The piece reader
     */
    public static <T> PieceReader<T> eachPiece(Function<ByteBuffer<?>, T> reader) {
        return new EachPieceReader<>(reader);
    }

    /**
     * Read the elements of a collection type, e.g. of a {@code Publisher<List<T>>}, within a
     * limit of the bytes of each element. A JSON stream is read value by value, each limited;
     * any other body, e.g. a JSON array, is read as one value of the collection type, so the
     * body as a whole is limited.
     *
     * @param reader         The reader
     * @param type           The collection type of an element
     * @param mediaType      The media type of the body
     * @param headers        The headers
     * @param input          The body
     * @param maxElementSize The maximum number of bytes of an element
     * @param <T>            The type of an element
     * @return The elements
     */
    public static <T> Publisher<? extends T> readCollections(ChunkedMessageBodyReader<T> reader,
                                                            Argument<T> type,
                                                            @Nullable MediaType mediaType,
                                                            Headers headers,
                                                            Publisher<ByteBuffer<?>> input,
                                                            long maxElementSize) {
        if (mediaType != null && mediaType.matches(MediaType.APPLICATION_JSON_STREAM_TYPE)) {
            // the values of a JSON stream are not unwrapped
            return reader.readChunked(type, mediaType, headers, input, maxElementSize);
        }
        return reader.readChunked(type, mediaType, headers, limit(input, maxElementSize));
    }

    private static Publisher<ByteBuffer<?>> limit(Publisher<ByteBuffer<?>> input, long maxSize) {
        if (maxSize == Long.MAX_VALUE) {
            return input;
        }
        return Flux.defer(() -> {
            long[] received = {0};
            return Flux.from(input).handle((buffer, sink) -> {
                received[0] += buffer.readableBytes();
                if (received[0] > maxSize) {
                    release(buffer);
                    sink.error(new ContentLengthExceededException(maxSize, received[0]));
                } else {
                    sink.next(buffer);
                }
            });
        });
    }

    private static void release(ByteBuffer<?> buffer) {
        if (buffer instanceof ReferenceCounted counted) {
            counted.release();
        }
    }

    /**
     * One element per piece.
     *
     * @param <T> The type of an element
     */
    private static final class EachPieceReader<T> implements PieceReader<T> {
        private final Function<ByteBuffer<?>, T> reader;
        private final ArrayDeque<ReadBuffer> pieces = new ArrayDeque<>(1);
        /**
         * The piece not polled yet: a reader of a publisher reads the next piece once this one
         * was polled, more pieces queue up only when they are read without polling.
         */
        private @Nullable ReadBuffer next;
        private boolean closed;

        EachPieceReader(Function<ByteBuffer<?>, T> reader) {
            this.reader = reader;
        }

        @Override
        public void read(ReadBuffer piece) {
            if (closed) {
                piece.close();
            } else if (next == null && pieces.isEmpty()) {
                next = piece;
            } else {
                pieces.add(piece);
            }
        }

        @Override
        public void complete() {
            // every piece is an element
        }

        @Override
        public @Nullable T poll() {
            ReadBuffer piece = next;
            if (piece != null) {
                next = pieces.poll();
            } else {
                return null;
            }
            ByteBuffer<?> buffer;
            try (piece) {
                buffer = piece.toByteBuffer();
            }
            // null means that no element is available: a piece read as null is refused, as
            // Flux.map refuses it
            return Objects.requireNonNull(reader.apply(buffer), "The reader of a piece returned null");
        }

        @Override
        public boolean isEmpty() {
            return next == null;
        }

        @Override
        public void close() {
            closed = true;
            if (next != null) {
                next.close();
                next = null;
            }
            ReadBuffer piece;
            while ((piece = pieces.poll()) != null) {
                piece.close();
            }
        }
    }
}
