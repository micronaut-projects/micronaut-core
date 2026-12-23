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
package io.micronaut.http.body;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.Readable;
import io.micronaut.http.MediaType;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.UnsupportedCharsetException;

/**
 * A {@link Readable} of the content of an HTTP message or of a part of one, as opposed to a resource that the
 * content names. Its {@link #asReader() reader} decodes with the charset of the content.
 *
 * @since 5.3.4
 */
@Internal
public final class ContentReadable implements Readable {

    private final StreamSupplier stream;
    private final Charset charset;
    private final String name;

    private ContentReadable(StreamSupplier stream, Charset charset, String name) {
        this.stream = stream;
        this.charset = charset;
        this.name = name;
    }

    /**
     * @param stream  The content, which can be read once
     * @param charset The charset of the content
     * @param name    The name of the readable
     * @return The readable
     */
    public static ContentReadable of(InputStream stream, Charset charset, String name) {
        return new ContentReadable(() -> stream, charset, name);
    }

    /**
     * @param content The content, which can be read any number of times
     * @param charset The charset of the content
     * @param name    The name of the readable
     * @return The readable
     */
    public static ContentReadable of(byte[] content, Charset charset, String name) {
        return new ContentReadable(() -> new ByteArrayInputStream(content), charset, name);
    }

    /**
     * @param stream  Opens the content each time it is read
     * @param charset The charset of the content
     * @param name    The name of the readable
     * @return The readable
     */
    public static ContentReadable of(StreamSupplier stream, Charset charset, String name) {
        return new ContentReadable(stream, charset, name);
    }

    /**
     * The charset that a content type declares. The sender chooses it, so one that is malformed or not supported
     * is ignored: the bytes of the content can be read either way.
     *
     * @param mediaType The content type, if any
     * @param fallback  The charset if none is declared, or if it cannot be resolved
     * @return The charset
     */
    public static Charset charset(@Nullable MediaType mediaType, Charset fallback) {
        if (mediaType == null) {
            return fallback;
        }
        try {
            return mediaType.getCharset().orElse(fallback);
        } catch (IllegalCharsetNameException | UnsupportedCharsetException e) {
            return fallback;
        }
    }

    @Override
    public InputStream asInputStream() throws IOException {
        return stream.open();
    }

    @Override
    public Reader asReader() throws IOException {
        return asReader(charset);
    }

    @Override
    public boolean exists() {
        return true;
    }

    @Override
    public String getName() {
        return name;
    }

    /**
     * Opens the content.
     */
    @FunctionalInterface
    public interface StreamSupplier {
        /**
         * @return The stream of the content
         * @throws IOException if the content cannot be opened
         */
        InputStream open() throws IOException;
    }
}
