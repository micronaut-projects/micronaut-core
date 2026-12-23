/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.http.body;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.io.Readable;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.io.buffer.ReferenceCounted;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.Headers;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.stream.BodyPublishers;
import io.micronaut.http.body.stream.PieceReaders;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.codec.CodecException;
import io.micronaut.runtime.ApplicationConfiguration;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.function.Supplier;

/**
 * The body reader that reads a text/plain string converting it into the argument type.
 *
 * @param <T> The body type
 * @author Denis Stepanov
 * @since 4.6
 */
@Produces(MediaType.TEXT_PLAIN)
@Consumes(MediaType.TEXT_PLAIN)
@Singleton
@Internal
public final class TextPlainObjectBodyReader<T> implements TypedMessageBodyReader<T>, ChunkedMessageBodyReader<T> {

    private final Charset defaultCharset;
    private final ConversionService conversionService;

    TextPlainObjectBodyReader(ApplicationConfiguration applicationConfiguration, ConversionService conversionService) {
        this.defaultCharset = applicationConfiguration.getDefaultCharset();
        this.conversionService = conversionService;
    }

    @Override
    public Argument<T> getType() {
        return (Argument<T>) Argument.OBJECT_ARGUMENT;
    }

    @Override
    public boolean isReadable(Argument<T> type, @Nullable MediaType mediaType) {
        return mediaType != null && mediaType.matches(MediaType.TEXT_PLAIN_TYPE);
    }

    @Override
    public T read(Argument<T> type, @Nullable MediaType mediaType, Headers httpHeaders, InputStream inputStream) throws CodecException {
        try {
            byte[] bytes = inputStream.readAllBytes();
            if (type.getType() == Readable.class) {
                return (T) ContentReadable.of(bytes, getCharset(type, mediaType), type.getName());
            }
            String string = new String(bytes, getCharset(type, mediaType));
            return conversionService.convertRequired(string, type);
        } catch (IOException e) {
            throw new CodecException("Failed to read InputStream", e);
        }
    }

    @Override
    public T read(Argument<T> type, @Nullable MediaType mediaType, Headers httpHeaders, ByteBuffer<?> byteBuffer) throws CodecException {
        return read0(type, byteBuffer, getCharset(type, mediaType));
    }

    private T read0(Argument<T> type, ByteBuffer<?> byteBuffer, Charset charset) {
        T conv;
        if (type.getType() == Readable.class) {
            // the text itself, not the resource it names
            conv = (T) ContentReadable.of(byteBuffer.toByteArray(), charset, type.getName());
        } else {
            conv = conversionService.convertRequired(byteBuffer.toString(charset), type);
        }
        if (byteBuffer instanceof ReferenceCounted rc) {
            rc.release();
        }
        return conv;
    }

    @Override
    public Publisher<T> readChunked(Argument<T> type, @Nullable MediaType mediaType, Headers httpHeaders, Publisher<ByteBuffer<?>> input) {
        return BodyPublishers.map(input, byteBuffer -> readChunk(byteBuffer, () -> read0(type, byteBuffer, getCharset(type, mediaType))));
    }

    @Override
    public PieceReader<T> openPieceReader(Argument<T> type, @Nullable MediaType mediaType, Headers httpHeaders, long maxElementSize) {
        Charset charset = getCharset(type, mediaType);
        return PieceReaders.eachPiece(byteBuffer -> readChunk(byteBuffer, () -> read0(type, byteBuffer, charset)));
    }

    private static <R> R readChunk(ByteBuffer<?> byteBuffer, Supplier<R> reader) {
        try {
            return reader.get();
        } catch (Throwable t) {
            // read0 releases on success only, and a chunk has no caller that releases it on failure
            if (byteBuffer instanceof ReferenceCounted rc) {
                rc.release();
            }
            throw t;
        }
    }

    /**
     * Only the charset of the {@code Content-Type} describes how the body is encoded. The
     * {@code Accept-Charset} header is a preference for the response and is not consulted.
     * A {@link Readable} gives access to the bytes, so a charset that is not supported does not fail it.
     */
    private Charset getCharset(Argument<T> type, @Nullable MediaType mediaType) {
        if (type.getType() == Readable.class) {
            return ContentReadable.charset(mediaType, defaultCharset);
        }
        if (mediaType == null) {
            return defaultCharset;
        }
        try {
            return mediaType.getCharset().orElse(defaultCharset);
        } catch (IllegalArgumentException e) {
            // IllegalCharsetNameException or UnsupportedCharsetException: the client sent a bad charset
            throw new CodecException("Unsupported charset in content type: " + mediaType, e);
        }
    }
}
