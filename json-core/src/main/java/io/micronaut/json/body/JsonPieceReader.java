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
package io.micronaut.json.body;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.type.Argument;
import io.micronaut.http.body.PieceReader;
import io.micronaut.http.codec.CodecException;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonValueBatchReader;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.Function;

/**
 * The {@link PieceReader} of JSON, without Reactive Streams: the {@link JsonChunkedProcessor}
 * splits the pieces into the bytes of the values, and a value is decoded when it is polled.
 *
 * @param <T> The type of an element
 * @author Denis Stepanov
 * @since 5.3.0
 */
@Internal
final class JsonPieceReader<T> implements PieceReader<T> {

    private static final byte[] ARRAY_START = {(byte) '['};
    private static final byte[] ARRAY_END = {(byte) ']'};
    private static final byte[] STREAM_END = {(byte) '\n'};

    private final JsonChunkedProcessor processor;
    private final Function<ReadBuffer, @Nullable T> valueReader;
    private final @Nullable JsonMapper batchMapper;
    private final @Nullable Argument<T> batchType;
    /**
     * Queued values not polled yet: either a {@link ReadBuffer} for a single value or a
     * {@link BatchEntry} for a contiguous batch of values in one chunk.
     */
    private final ArrayDeque<Object> values = new ArrayDeque<>(1);
    private boolean closed;

    /**
     * @param processor   The processor that splits the pieces into values, configured for the
     *                    JSON to read: a stream of values, or the elements of an array
     * @param valueReader Decodes the bytes of a value, and closes them
     */
    JsonPieceReader(JsonChunkedProcessor processor, Function<ReadBuffer, @Nullable T> valueReader) {
        this(processor, valueReader, null, null);
    }

    /**
     * @param processor   The processor that splits the pieces into values
     * @param valueReader Decodes a single value buffer
     * @param batchMapper Optional mapper supporting {@link JsonMapper#createBatchReader}
     * @param batchType   The target element type for batch reading
     */
    JsonPieceReader(JsonChunkedProcessor processor,
                    Function<ReadBuffer, @Nullable T> valueReader,
                    @Nullable JsonMapper batchMapper,
                    @Nullable Argument<T> batchType) {
        this.processor = processor;
        this.valueReader = valueReader;
        this.batchMapper = batchMapper;
        this.batchType = batchType;
    }

    @Override
    public void read(ReadBuffer piece) throws IOException {
        if (closed) {
            piece.close();
            return;
        }
        if (batchMapper != null && batchType != null) {
            processor.feed(piece, values::add, this::addBatch);
        } else {
            processor.feed(piece, values::add);
        }
    }

    private void addBatch(byte[] bytes, int offset, int length, int count, boolean arrayElements, boolean enclosed) {
        values.add(new BatchEntry<>(bytes, offset, length, count, arrayElements, enclosed));
    }

    @Override
    public void complete() throws IOException {
        if (!closed) {
            processor.finish(values::add);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public @Nullable T poll() {
        Object head = values.peek();
        if (head == null) {
            return null;
        }
        @Nullable T element;
        if (head instanceof ReadBuffer value) {
            values.poll();
            try {
                element = valueReader.apply(value);
            } finally {
                // a no-op once the reader consumed it, else what a failed reading left
                value.close();
            }
        } else {
            BatchEntry<T> batch = (BatchEntry<T>) head;
            element = pollBatch(batch);
        }
        if (element == null) {
            // null means that no element is available: a JSON null is not an element, as the
            // reactive readers refuse it
            throw new CodecException("A JSON null is not an element of a JSON array or stream");
        }
        return element;
    }

    private @Nullable T pollBatch(BatchEntry<T> batch) {
        JsonMapper mapper = Objects.requireNonNull(batchMapper);
        Argument<T> type = Objects.requireNonNull(batchType);
        JsonValueBatchReader<T> reader = batch.reader;
        if (reader == null) {
            try {
                reader = mapper.createBatchReader(batch.bytes, batch.offset, batch.length, batch.arrayElements, batch.enclosed, type);
            } catch (IOException e) {
                values.poll();
                batch.close();
                throw new CodecException("Error decoding JSON stream for type [" + type.getName() + "]: " + e.getMessage(), e);
            }
            batch.reader = reader;
        }
        Exception nextFailure = batch.nextFailure;
        if (nextFailure != null) {
            values.poll();
            batch.close();
            throw decodingFailure(type, nextFailure);
        }
        @Nullable T element;
        boolean more;
        try {
            element = reader.next();
            // a parser checks what follows a value only when it reads on: it reads on before the
            // value is returned, so that e.g. a number followed by "x" fails as it does on its
            // own, and the batch has to end after its last value. The next value reuses the token
            try {
                more = reader.hasNext();
            } catch (IOException | RuntimeException e) {
                // reading on fails on the next value too, e.g. on a limit: that value fails when
                // it is polled, as it does if the batch ends before it, and this value fails only
                // if it fails on its own
                readAlone(batch, mapper, type);
                if (batch.remaining <= 1) {
                    throw e;
                }
                batch.nextFailure = e;
                batch.remaining--;
                return element;
            }
        } catch (IOException | RuntimeException e) {
            values.poll();
            batch.close();
            throw decodingFailure(type, e);
        }
        if (--batch.remaining <= 0) {
            values.poll();
            batch.close();
            if (more) {
                throw new CodecException("Error decoding JSON stream for type [" + type.getName() + "]: more values than the batch has");
            }
        }
        return element;
    }

    /**
     * Read the value of a batch that was read last on its own, as it is read if the batch ends
     * after it. Only called once reading on after the value failed, to tell whether the value
     * failed or what follows it: the processor separates the values of a batch by whitespace
     * and at most one comma (JsonChunkedProcessor#detectBatchFraming), so the value is found
     * again as the processor found it. The value was bound already: it is skipped, which reads
     * its JSON without calling the deserializer of its type a second time.
     *
     * @throws IOException If the value fails on its own
     */
    private static <T> void readAlone(BatchEntry<T> batch, JsonMapper mapper, Argument<T> type) throws IOException {
        int index = batch.count - batch.remaining;
        JsonCounter counter = new JsonCounter();
        if (batch.arrayElements) {
            counter.unwrapTopLevelArray();
            counter.feed(ARRAY_START, 0, 1);
        }
        long base = counter.position();
        int found = 0;
        // the batch, then what ends its last value
        byte[][] inputs = {batch.bytes, batch.arrayElements ? ARRAY_END : STREAM_END};
        for (byte[] input : inputs) {
            int i = input == batch.bytes ? batch.offset : 0;
            int end = input == batch.bytes ? batch.offset + batch.length : input.length;
            while (i < end) {
                i = counter.feed(input, i, end);
                JsonCounter.BufferRegion region = counter.pollFlushedRegion();
                if (region != null && found++ == index) {
                    int start = batch.offset + Math.toIntExact(region.start() - base);
                    int length = Math.toIntExact(Math.min(region.end() - base, batch.length) - (region.start() - base));
                    try (JsonValueBatchReader<T> alone = mapper.createBatchReader(batch.bytes, start, length, batch.arrayElements, false, type)) {
                        alone.skip();
                        alone.hasNext();
                    }
                    return;
                }
            }
        }
        throw new IllegalStateException("The batch has fewer values than it was created with");
    }

    private static RuntimeException decodingFailure(Argument<?> type, Exception e) {
        if (e instanceof RuntimeException re) {
            return re;
        }
        return new CodecException("Error decoding JSON stream for type [" + type.getName() + "]: " + e.getMessage(), e);
    }

    @Override
    public boolean isEmpty() {
        return values.isEmpty();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        processor.discard();
        Object entry;
        while ((entry = values.poll()) != null) {
            if (entry instanceof ReadBuffer value) {
                value.close();
            } else if (entry instanceof BatchEntry<?> batch) {
                batch.close();
            }
        }
    }

    private static final class BatchEntry<T> {
        final byte[] bytes;
        final int offset;
        final int length;
        final boolean arrayElements;
        final boolean enclosed;
        final int count;
        int remaining;
        @Nullable JsonValueBatchReader<T> reader;
        /**
         * The failure to read on after the last value read, which the next poll throws.
         */
        @Nullable Exception nextFailure;

        BatchEntry(byte[] bytes, int offset, int length, int remaining, boolean arrayElements, boolean enclosed) {
            this.bytes = bytes;
            this.offset = offset;
            this.length = length;
            this.count = remaining;
            this.remaining = remaining;
            this.arrayElements = arrayElements;
            this.enclosed = enclosed;
        }

        void close() {
            if (reader != null) {
                reader.close();
                reader = null;
            }
        }
    }
}
