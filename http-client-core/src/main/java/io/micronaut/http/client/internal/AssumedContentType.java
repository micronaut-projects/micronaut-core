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
package io.micronaut.http.client.internal;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyReader;
import io.micronaut.http.client.ClientAttributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.Buffer;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Reads the body of a response without a {@code Content-Type} to a request of a declarative
 * client: the body is assumed to have a type that the request accepts.
 *
 * @param mediaTypes The media types to try in order, empty to assume nothing
 * @since 5.4.0
 */
@Internal
public record AssumedContentType(List<MediaType> mediaTypes) {

    /**
     * Assumes nothing.
     */
    public static final AssumedContentType NONE = new AssumedContentType(List.of());

    private static final Logger LOG = LoggerFactory.getLogger(AssumedContentType.class);

    /**
     * @param request  The request the client was called with
     * @param sent     The request that was sent, after the filters and the redirects
     * @param response The response
     * @return The media types to assume for the response
     */
    public static AssumedContentType of(HttpRequest<?> request, HttpRequest<?> sent, HttpResponse<?> response) {
        if (response.getHeaders().contains(HttpHeaders.CONTENT_TYPE) || ClientAttributes.getInvocationContext(request).isEmpty()) {
            return NONE;
        }
        List<MediaType> accepted = sent.getHeaders().accept().stream()
            // a range does not say how to read the body
            .filter(mediaType -> !mediaType.getType().contains("*") && !mediaType.getSubtype().contains("*"))
            // a quality of zero means not acceptable
            .filter(mediaType -> mediaType.getQualityAsNumber().signum() > 0)
            .toList();
        return accepted.isEmpty() ? NONE : new AssumedContentType(accepted);
    }

    /**
     * Read the body as the first of the media types that can be read into the type. A body that
     * is not of any of them is left to the caller.
     *
     * @param registry The readers
     * @param type     The type to read
     * @param headers  The headers of the response
     * @param body     Supplies the body for each attempt
     * @param <T>      The type to read
     * @return The value, or empty if the {@code Content-Type} is present, the type is a raw type
     * or the body can't be read
     */
    public <T> Optional<T> read(MessageBodyHandlerRegistry registry, Argument<T> type, HttpHeaders headers, Supplier<ByteBuffer<?>> body) {
        if (mediaTypes.isEmpty() || headers.contains(HttpHeaders.CONTENT_TYPE) || isRaw(type.getType())) {
            return Optional.empty();
        }
        for (MediaType mediaType : mediaTypes) {
            MessageBodyReader<T> reader = registry.findReader(type, List.of(mediaType)).orElse(null);
            if (reader == null || !reader.isReadable(type, mediaType)) {
                continue;
            }
            try {
                T value = reader.read(type, mediaType, headers, body.get());
                if (value != null) {
                    return Optional.of(value);
                }
            } catch (RuntimeException e) {
                LOG.debug("The response has no Content-Type, and its body can't be read as the accepted type [{}] into [{}]", mediaType, type);
            }
        }
        return Optional.empty();
    }

    /**
     * Whether a type is a single value that type conversion reads from plain text, such as a
     * number, a date or an enum. The conversion goes first for these, so that plain text isn't
     * misread.
     *
     * @param type The type
     * @return Whether the type is a single value
     */
    public static boolean isSimpleValue(Class<?> type) {
        return type.isPrimitive() || type.isEnum() || ClassUtils.isJavaBasicType(type);
    }

    private static boolean isRaw(Class<?> type) {
        return type == Object.class
            || type == byte[].class
            || type == char[].class
            || CharSequence.class.isAssignableFrom(type)
            || ByteBuffer.class.isAssignableFrom(type)
            || ReadBuffer.class.isAssignableFrom(type)
            || Buffer.class.isAssignableFrom(type)
            || InputStream.class.isAssignableFrom(type);
    }
}
