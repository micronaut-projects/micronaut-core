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
package io.micronaut.http.client.jdk;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.body.AvailableByteBody;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.internal.RawHttpRequestWrapper;
import io.micronaut.http.codec.MediaTypeCodec;
import io.micronaut.http.codec.MediaTypeCodecRegistry;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Utility class to create {@link HttpRequest.Builder} from a Micronaut HTTP Request.
 *
 * @author Sergio del Amo
 * @since 4.0.0
 */
@Internal
@Experimental
public final class HttpRequestFactory {

    /**
     * The headers of the request that are not sent. Like the Netty client, the JDK client frames
     * the body itself and manages the connection, so the framing headers and the
     * {@code Connection} header of the request would contradict what it sends.
     */
    private static final Set<String> SKIPPED_HEADERS = Set.of(
        "transfer-encoding",
        "content-length",
        "connection"
    );

    private HttpRequestFactory() {
    }

    public static <I> HttpRequest.Builder builder(
        URI uri, io.micronaut.http.HttpRequest<I> request,
        HttpClientConfiguration configuration,
        @Nullable Argument<?> bodyType,
        @Nullable MediaTypeCodecRegistry mediaTypeCodecRegistry,
        @Nullable MessageBodyHandlerRegistry messageBodyHandlerRegistry
    ) {
        MutableHttpRequest<I> mutableHttpRequest = request.toMutableRequest();
        final HttpRequest.Builder builder = HttpRequest.newBuilder().uri(uri);
        configuration.getReadTimeout().ifPresent(builder::timeout);
        boolean hasBody;
        if (mutableHttpRequest.getMethod() == HttpMethod.GET) {
            builder.GET();
            hasBody = false;
        } else {
            HttpRequest.BodyPublisher bodyPublisher = publisherForRequest(mutableHttpRequest, bodyType, mediaTypeCodecRegistry, messageBodyHandlerRegistry);
            // the name of a custom method, e.g. PROPFIND, not CUSTOM
            builder.method(mutableHttpRequest.getMethodName(), bodyPublisher);
            // a body of an unknown length is -1
            hasBody = bodyPublisher.contentLength() != 0;
        }
        mutableHttpRequest.getHeaders().forEach((name, values) -> {
            if (!SKIPPED_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                values.forEach(value -> builder.header(name, value));
            }
        });
        // a request without a body, e.g. the GET of a redirect, has no content type
        if (hasBody && mutableHttpRequest.getContentType().isEmpty()) {
            builder.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON);
        }
        configuration.getReadTimeout().ifPresent(builder::timeout);
        return builder;
    }

    private static <I> HttpRequest.BodyPublisher publisherForRequest(
        MutableHttpRequest<I> request,
        @Nullable Argument<?> bodyType,
        @Nullable MediaTypeCodecRegistry mediaTypeCodecRegistry,
        @Nullable MessageBodyHandlerRegistry messageBodyHandlerRegistry
    ) {
        if (request instanceof RawHttpRequestWrapper<?> raw && !raw.isBodyReplaced()) {
            OptionalLong length = raw.byteBody().expectedLength();
            if (length.isPresent() && length.getAsLong() == 0) {
                // BodyPublishers.fromPublisher only takes a positive length. There is nothing to
                // send, so the empty bytes are released now
                raw.close();
                return HttpRequest.BodyPublishers.noBody();
            }
            if (raw.byteBody() instanceof AvailableByteBody available) {
                // An in-memory body can be materialized once into a replayable BodyPublisher so
                // body-preserving redirects (307, 308, or non-POST 301/302) can resend it
                byte[] bytes = available.toByteArray();
                raw.close();
                return HttpRequest.BodyPublishers.ofByteArray(bytes);
            }
            // the bytes are only claimed when the JDK client sends the body: if it never does,
            // e.g. when the connection is refused, the exchange releases them
            Flow.Publisher<ByteBuffer> buffers = JdkFlowAdapter.publisherToFlowPublisher(
                Flux.defer(() -> raw.byteBody().toByteArrayPublisher()).map(ByteBuffer::wrap));
            HttpRequest.BodyPublisher publisher = length.isPresent()
                ? HttpRequest.BodyPublishers.fromPublisher(buffers, length.getAsLong())
                : HttpRequest.BodyPublishers.fromPublisher(buffers);
            return new SingleUseBodyPublisher(publisher);
        }
        if (!HttpMethod.permitsRequestBody(request.getMethod())) {
            return HttpRequest.BodyPublishers.noBody();
        }
        Optional<?> body = request.getBody();
        if (body.isPresent()) {
            Object bodyValue = body.get();
            MediaType requestContentType = request.getContentType().orElse(MediaType.APPLICATION_JSON_TYPE);
            if (requestContentType.equals(MediaType.APPLICATION_FORM_URLENCODED_TYPE)) {
                if (bodyValue instanceof CharSequence) {
                    return HttpRequest.BodyPublishers.ofString(bodyValue.toString(), request.getCharacterEncoding());
                }
                if (bodyValue instanceof Map<?, ?> mapBody) {
                    return HttpRequest.BodyPublishers.ofString(encodeBody(mapBody, request.getCharacterEncoding()));
                }
            }
            if (Publishers.isConvertibleToPublisher(bodyValue)) {
                throw unsupportedBodyType(bodyValue.getClass(), requestContentType.toString());
            }
            if (bodyValue instanceof CharSequence) {
                return HttpRequest.BodyPublishers.ofString(bodyValue.toString(), request.getCharacterEncoding());
            }
            if (mediaTypeCodecRegistry != null) {
                Optional<MediaTypeCodec> registeredCodec = mediaTypeCodecRegistry.findCodec(requestContentType);
                var encoded = registeredCodec.map(codec -> {
                        if (bodyType != null && bodyType.isInstance(bodyValue)) {
                            return codec.encode((Argument<Object>) bodyType, bodyValue);
                        }
                        return codec.encode(bodyValue);
                    })
                    .orElse(null);
                if (encoded != null) {
                    return HttpRequest.BodyPublishers.ofByteArray(encoded);
                }
            }
            if (messageBodyHandlerRegistry != null) {
                Argument<Object> bodyArgument = bodyType != null && bodyType.isInstance(bodyValue) ? (Argument<Object>) bodyType : Argument.ofInstance(bodyValue);
                MessageBodyWriter<Object> messageBodyWriter = messageBodyHandlerRegistry.findWriter(bodyArgument, requestContentType).orElse(null);
                if (messageBodyWriter != null) {
                    ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
                    messageBodyWriter.writeTo(
                        bodyArgument,
                        requestContentType,
                        bodyValue,
                        request.getHeaders(),
                        byteArrayOutputStream
                    );
                    return HttpRequest.BodyPublishers.ofByteArray(byteArrayOutputStream.toByteArray());
                }
            }
            throw unsupportedBodyType(bodyValue.getClass(), requestContentType.toString());
        }
        return HttpRequest.BodyPublishers.noBody();
    }

    private static String encodeBody(Map<?, ?> mapBody, Charset characterEncoding) {
        return mapBody
            .entrySet()
            .stream()
            .filter(entry -> entry.getKey() != null && entry.getValue() != null)
            .flatMap(entry -> {
                String key = URLEncoder.encode(entry.getKey().toString(), characterEncoding);
                Stream<?> values = entry.getValue() instanceof Collection<?> collection ? collection.stream() : Stream.of(entry.getValue());
                return values
                    .filter(Objects::nonNull)
                    .map(value -> key + "=" + URLEncoder.encode(value.toString(), characterEncoding));
            })
            .collect(Collectors.joining("&"));
    }

    private static UnsupportedOperationException unsupportedBodyType(Class<?> clazz, String contentType) {
        return new UnsupportedOperationException("Body of type [" + clazz + "] as " + contentType + " is not yet supported");
    }

    /**
     * Marks a {@link HttpRequest.BodyPublisher} backed by a one-shot {@code ByteBody} stream
     * so redirects that preserve the body can fail clearly instead of re-subscribing to a
     * claimed body.
     *
     * @param delegate The underlying body publisher
     */
    record SingleUseBodyPublisher(HttpRequest.BodyPublisher delegate) implements HttpRequest.BodyPublisher {
        @Override
        public long contentLength() {
            return delegate.contentLength();
        }

        @Override
        public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
            delegate.subscribe(subscriber);
        }
    }
}
