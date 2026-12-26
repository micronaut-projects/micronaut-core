/*
 * Copyright 2017-2021 original authors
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
package io.micronaut.json;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.type.Argument;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Processor;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Common abstraction for mapping json to data structures.
 *
 * @author Jonas Konrad
 * @since 3.1
 */
@Experimental
public interface JsonMapper {
    /**
     * Specialize this mapper for the given type. Read and write operations on the returned mapper
     * may only be called with that type.
     *
     * @param type The type to read or write
     * @return The specialized {@link JsonMapper}.
     */
    default JsonMapper createSpecific(Argument<?> type) {
        return this;
    }

    /**
     * Transform a {@link JsonNode} to a value of the given type.
     *
     * @param tree The input json data.
     * @param type The type to deserialize.
     * @param <T> Type variable of the return type.
     * @return The deserialized value.
     * @throws IOException IOException
     */
    @Nullable
    <T> T readValueFromTree(JsonNode tree, Argument<T> type) throws IOException;

    /**
     * Transform a {@link JsonNode} to a value of the given type.
     *
     * @param tree The input json data.
     * @param type The type to deserialize.
     * @param <T> Type variable of the return type.
     * @return The deserialized value.
     * @throws IOException IOException
     */
    @Nullable
    default <T> T readValueFromTree(JsonNode tree, Class<T> type) throws IOException {
        return readValueFromTree(tree, Argument.of(type));
    }

    /**
     * Parse and map json from the given stream.
     *
     * @param inputStream The input data.
     * @param type The type to deserialize to.
     * @param <T> Type variable of the return type.
     * @return The deserialized object.
     * @throws IOException IOException
     */
    @Nullable
    <T> T readValue(InputStream inputStream, Argument<T> type) throws IOException;

    /**
     * Read a value from the given input stream for the given type.
     *
     * @param inputStream The input stream
     * @param type The type
     * @param <T> The generic type
     * @return The value or {@code null} if it decodes to null
     * @throws IOException If an unrecoverable error occurs
     */
    default @Nullable <T> T readValue(InputStream inputStream, Class<T> type) throws IOException {
        Objects.requireNonNull(type, "Type cannot be null");
        return readValue(inputStream, Argument.of(type));
    }

    /**
     * Parse and map json from the given byte array.
     *
     * @param byteArray The input data.
     * @param type The type to deserialize to.
     * @param <T> Type variable of the return type.
     * @return The deserialized object.
     * @throws IOException IOException
     */
    @Nullable
    <T> T readValue(byte[] byteArray, Argument<T> type) throws IOException;

    /**
     * Parse and map json from the given byte buffer.
     *
     * @param byteBuffer The input data.
     * @param type The type to deserialize to.
     * @param <T> Type variable of the return type.
     * @return The deserialized object.
     * @throws IOException IOException
     * @deprecated Prefer {@link #readValue(ReadBuffer, Argument)}
     */
    @Nullable
    @Deprecated(since = "5.0.0")
    default <T> T readValue(ByteBuffer<?> byteBuffer, Argument<T> type) throws IOException {
        return readValue(byteBuffer.toByteArray(), type);
    }

    /**
     * Parse and map json from the given read buffer.
     *
     * @param readBuffer The input data.
     * @param type       The type to deserialize to.
     * @param <T>        Type variable of the return type.
     * @return The deserialized object.
     * @throws IOException IOException
     * @since 5.0.0
     */
    @Nullable
    default <T> T readValue(ReadBuffer readBuffer, Argument<T> type) throws IOException {
        return readValue(readBuffer.toArray(), type);
    }

    /**
     * Whether this mapper supports {@link #createBatchReader(byte[], int, int, boolean, boolean, Argument)}.
     *
     * @return {@code true} if batch reading is supported
     * @since 5.3.0
     */
    @Experimental
    default boolean supportsBatchReading() {
        return false;
    }

    /**
     * Create a lazy batch reader over {@code length} UTF-8 JSON bytes containing multiple complete
     * values. When {@code arrayElements} is {@code true}, the values are separated by commas (as
     * inside a JSON array); otherwise they are separated by whitespace (as in a JSON stream).
     * The reader reads no byte outside of the given range, except the brackets of an enclosed
     * batch of array elements. Only called when the mapper
     * {@link #supportsBatchReading() supports batch reading}.
     *
     * @param bytes         The UTF-8 bytes
     * @param offset        The start offset of the first value
     * @param length        The byte length through the end of the last value
     * @param arrayElements Whether values are comma-separated array elements
     * @param enclosed      Whether the array elements are enclosed by the brackets of their array
     *                      at {@code bytes[offset - 1]} and {@code bytes[offset + length]}, bytes the
     *                      caller holds like the range, so that the reader may read them
     * @param type          The target element type
     * @param <T>           The target type
     * @return A batch reader
     * @throws IOException If parser creation fails
     * @throws UnsupportedOperationException If this mapper does not support batch reading
     * @since 5.3.0
     */
    @Experimental
    default <T> JsonValueBatchReader<T> createBatchReader(byte[] bytes, int offset, int length, boolean arrayElements, boolean enclosed, Argument<T> type) throws IOException {
        throw new UnsupportedOperationException("This JSON mapper does not support batch reading");
    }

    /**
     * Parse and map json from the given string.
     *
     * @param string The input data.
     * @param type The type to deserialize to.
     * @param <T> Type variable of the return type.
     * @return The deserialized object.
     * @throws IOException IOException
     */
    @Nullable
    default <T> T readValue(String string, Argument<T> type) throws IOException {
        return readValue(string.getBytes(StandardCharsets.UTF_8), type);
    }

    /**
     * Read a value from the byte array for the given type.
     *
     * @param byteArray The byte array
     * @param type The type
     * @param <T> The generic type
     * @return The value or {@code null} if it decodes to null
     * @throws IOException If an unrecoverable error occurs
     * @since 4.0.0
     */
    default @Nullable <T> T readValue(byte [] byteArray, Class<T> type) throws IOException {
        Objects.requireNonNull(type, "Type cannot be null");
        return readValue(byteArray, Argument.of(type));
    }

    /**
     * Read a value from the given string for the given type.
     *
     * @param string The string
     * @param type The type
     * @param <T> The generic type
     * @return The value or {@code null} if it decodes to null
     * @throws IOException If an unrecoverable error occurs
     */
    default @Nullable <T> T readValue(String string, Class<T> type) throws IOException {
        Objects.requireNonNull(type, "Type cannot be null");
        return readValue(string, Argument.of(type));
    }

    /**
     * Create a reactive {@link Processor} that accepts json bytes and parses them as {@link JsonNode}s.
     *
     * @param onSubscribe An additional function to invoke with this processor when the returned processor is subscribed to.
     * @param streamArray Whether to return a top-level json array as a stream of elements rather than a single array.
     * @return The reactive processor.
     */
    @Deprecated
    default Processor<byte[], JsonNode> createReactiveParser(Consumer<Processor<byte[], JsonNode>> onSubscribe, boolean streamArray) {
        throw new UnsupportedOperationException("Reactive parser not supported");
    }

    /**
     * Transform an object value to a json tree.
     *
     * @param value The object value to transform.
     * @return The json representation.
     * @throws IOException If there are any mapping exceptions (e.g. illegal values).
     */
    JsonNode writeValueToTree(@Nullable Object value) throws IOException;

    /**
     * Transform an object value to a json tree.
     *
     * @param type The object type
     * @param value The object value to transform.
     * @param <T> The type variable of the type.
     * @return The json representation.
     * @throws IOException If there are any mapping exceptions (e.g. illegal values).
     */
    <T> JsonNode writeValueToTree(Argument<T> type, @Nullable T value) throws IOException;

    /**
     * Write an object as json.
     *
     * @param outputStream The stream to write to.
     * @param object The object to serialize.
     * @throws IOException IOException
     */
    void writeValue(OutputStream outputStream, @Nullable Object object) throws IOException;

    /**
     * Write an object as json.
     *
     * @param outputStream The stream to write to.
     * @param type The object type
     * @param object The object to serialize.
     * @param <T> The generic type
     * @throws IOException IOException
     */
    <T> void writeValue(OutputStream outputStream, Argument<T> type, @Nullable T object) throws IOException;

    /**
     * Open a writer for a sequence of values of the given type that are written one at a time to
     * the same output stream, such as the elements of a streamed response. Where each call of
     * {@link #writeValue(OutputStream, Argument, Object)} sets up the state of a serialization,
     * such as the generator of the mapper, the returned writer keeps that state across the values,
     * which is cheaper when many values go to one stream. The writer emits nothing between the
     * values, so the caller frames the sequence.
     *
     * <p>The default implementation calls {@link #writeValue(OutputStream, Argument, Object)} for
     * every value, with a view of the stream that the mapper cannot close: the stream is closed
     * when the writer is.
     *
     * @param outputStream The stream to write to
     * @param type         The type of the values
     * @param <T>          The type of the values
     * @return The writer
     * @throws IOException If the writer cannot be created
     * @since 5.3.0
     */
    @Experimental
    default <T> JsonStreamWriter<T> createStreamWriter(OutputStream outputStream, Argument<T> type) throws IOException {
        Objects.requireNonNull(outputStream, "Output stream cannot be null");
        Objects.requireNonNull(type, "Type cannot be null");
        // a mapper may close the stream it wrote a value to: only the writer closes the target
        OutputStream nonClosing = new FilterOutputStream(outputStream) {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                out.write(b, off, len);
            }

            @Override
            public void close() throws IOException {
                out.flush();
            }
        };
        return new JsonStreamWriter<>() {
            @Override
            public void write(@Nullable T value) throws IOException {
                writeValue(nonClosing, type, value);
            }

            @Override
            public void close() throws IOException {
                outputStream.close();
            }
        };
    }

    /**
     * Write an object as json.
     *
     * @param object The object to serialize.
     * @return The serialized encoded json.
     * @throws IOException IOException
     */
    byte[] writeValueAsBytes(@Nullable Object object) throws IOException;

    /**
     * Write an object as json.
     *
     * @param type The object type
     * @param object The object to serialize.
     * @param <T> The generic type
     * @return The serialized encoded json.
     * @throws IOException IOException
     */
    <T> byte[] writeValueAsBytes(Argument<T> type, @Nullable T object) throws IOException;

    /**
     * Write the given value as a string.
     *
     * @param object The object
     * @return The string
     * @throws IOException If an unrecoverable error occurs
     * @since 4.0.0
     */
    default String writeValueAsString(@Nullable Object object) throws IOException {
        return new String(writeValueAsBytes(object), StandardCharsets.UTF_8);
    }

    /**
     * Write the given value as a string.
     *
     * @param type The type, never {@code null}
     * @param object The object
     * @param <T> The generic type
     * @return The string
     * @throws IOException If an unrecoverable error occurs
     * @since 4.0.0
     */
    default <T> String writeValueAsString(Argument<T> type, @Nullable T object) throws IOException {
        return writeValueAsString(type, object, StandardCharsets.UTF_8);
    }

    /**
     * Write the given value as a string.
     *
     * @param type The type, never {@code null}
     * @param object The object
     * @param charset The charset, never {@code null}
     * @param <T> The generic type
     * @return The string
     * @throws IOException If an unrecoverable error occurs
     * @since 4.0.0
     */
    default <T> String writeValueAsString(Argument<T> type, @Nullable T object, Charset charset) throws IOException {
        Objects.requireNonNull(charset, "Charset cannot be null");
        byte[] bytes = writeValueAsBytes(type, object);
        return new String(bytes, charset);
    }

    /**
     * Update an object from json data.
     *
     * @param value The object to update.
     * @param tree The json data to update from.
     * @throws IOException If there are any mapping exceptions (e.g. illegal values).
     * @throws UnsupportedOperationException If this operation is not supported.
     */
    @Experimental
    default void updateValueFromTree(Object value, JsonNode tree) throws IOException {
        throw new UnsupportedOperationException();
    }

    /**
     * Create a mapper with additional restrictions on the {@code readValue} methods, which
     * read one JSON document per call. The original mapper is unaffected. Creating the copy
     * can be expensive: create it once and reuse it. Options that add no restriction, such as
     * {@link JsonReadOptions#DEFAULT}, may return this mapper.
     *
     * <p>Call this method before {@link #createSpecific} or {@link #cloneWithViewClass}.
     * Mappers derived from the returned mapper, for example with {@link #cloneWithFeatures},
     * may relax these restrictions.
     *
     * <p>A mapper that does not support read options throws
     * {@link UnsupportedOperationException}. Do not fall back to an unrestricted mapper to read
     * untrusted input in that case: reject the input or fail instead.
     *
     * <p>A read that breaks a restriction throws an exception, whose type depends on the
     * implementation: invalid syntax is reported as a {@link JsonSyntaxException}, but other
     * violations may be reported with unchecked exceptions of the underlying library.
     *
     * <p>For example, to read a single JSON document with at most 64 levels of nesting:
     * {@snippet :
     * JsonMapper strict = mapper.cloneWithReadOptions(JsonReadOptions.strict(64));
     * JsonNode document = strict.readValue(bytes, Argument.of(JsonNode.class));
     * }
     *
     * <p>Experimental: this API may change in a future minor release.
     *
     * @param options The restrictions to apply
     * @return A mapper configured with the requested restrictions
     * @throws UnsupportedOperationException If this mapper cannot apply the requested restrictions
     * @since 5.3.3
     */
    @Experimental
    default JsonMapper cloneWithReadOptions(JsonReadOptions options) {
        throw new UnsupportedOperationException("JSON mapper " + getClass().getName() + " does not support read options");
    }

    /**
     * Create a copy of this mapper with the given json features as returned by {@link #detectFeatures}.
     *
     * @param features The json features to configure.
     * @return A new mapper.
     */
    default JsonMapper cloneWithFeatures(JsonFeatures features) {
        throw new UnsupportedOperationException();
    }

    /**
     * Detect {@link JsonFeatures} from the given annotation data.
     *
     * @param annotations The annotations to scan.
     * @return The json features for use in {@link #cloneWithFeatures}, or an empty optional if there were no feature
     * annotations detected (or feature annotations are not supported).
     */
    default Optional<JsonFeatures> detectFeatures(AnnotationMetadata annotations) {
        return Optional.empty();
    }

    /**
     * Create a copy of this mapper with the given view class.
     *
     * @param viewClass The view class to use for serialization and deserialization.
     * @return A new mapper.
     * @throws UnsupportedOperationException If views are not supported by this mapper.
     */
    default JsonMapper cloneWithViewClass(Class<?> viewClass) {
        throw new UnsupportedOperationException();
    }

    /**
     * @return The configured stream config.
     */
    JsonStreamConfig getStreamConfig();

    /**
     * Resolves the default {@link JsonMapper}.
     *
     * @return The default {@link JsonMapper}
     * @throws IllegalStateException If no {@link JsonMapper} implementation exists on the classpath.
     * @since 4.0.0
     */
    static JsonMapper createDefault() {
        AtomicReference<IllegalStateException> ex = new AtomicReference<>();
        return ServiceLoader.load(JsonMapperSupplier.class).stream()
            .flatMap(p -> {
                try {
                    JsonMapperSupplier supplier = p.get();
                    return Stream.ofNullable(supplier);
                } catch (Exception e) {
                    addException(ex, e);
                    return Stream.empty();
                }
            })
            .sorted(OrderUtil.COMPARATOR_ZERO)
            .flatMap(jsonMapperSupplier -> {
                try {
                    return Stream.of(jsonMapperSupplier.get());
                } catch (Exception e) {
                    addException(ex, e);
                    return Stream.empty();
                }
            })
            .findFirst()
            .orElseThrow(() -> {
                if (ex.get() != null) {
                    return ex.get();
                } else {
                    return new IllegalStateException("No default JsonMapper implementation found");
                }
            });
    }

    private static void addException(AtomicReference<IllegalStateException> ref, Exception toAdd) {
        ref.updateAndGet(existing -> {
            if (existing == null) {
                return new IllegalStateException("Failed to initialize default JsonMapper", toAdd);
            } else {
                existing.addSuppressed(toAdd);
                return existing;
            }
        });
    }
}
