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
package io.micronaut.http.client.internal;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.type.Argument;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableByteBodyHttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.stream.AvailableByteArrayBody;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * The bytes of the mutable copy of a response that was read whole. The body is decoded per the
 * headers the copy has when the body is read, so that a client filter can correct them. A body that
 * was decoded already is kept until the {@code Content-Type} changes.
 *
 * @param <B> The body type
 * @since 5.4.0
 */
@Internal
public final class RedecodedResponse<B> implements ByteBodyHttpResponse<B> {

    private final HttpResponse<B> received;
    private final CloseableByteBody bytes;
    private final Function<HttpHeaders, HttpResponse<B>> withHeaders;
    /**
     * The headers of the mutable copy.
     */
    private HttpHeaders headers;
    /**
     * The response that decodes the body, and the content type it decodes it with.
     */
    private HttpResponse<B> current;
    private @Nullable String currentContentType;

    private RedecodedResponse(HttpResponse<B> received, CloseableByteBody bytes, Function<HttpHeaders, HttpResponse<B>> withHeaders) {
        this.received = received;
        this.bytes = bytes;
        this.withHeaders = withHeaders;
        this.headers = received.getHeaders();
        this.current = received;
        this.currentContentType = headers.get(HttpHeaders.CONTENT_TYPE);
    }

    /**
     * @param received    The received response
     * @param bytes       The bytes of its body, which are not changed
     * @param withHeaders The received response, decoding its body with the current values of other
     *                    headers. It may keep what was decoded for the same {@code Content-Type}
     * @param <B>         The body type
     * @return The mutable copy of the response
     */
    public static <B> MutableHttpResponse<?> mutable(HttpResponse<B> received, byte[] bytes, Function<HttpHeaders, HttpResponse<B>> withHeaders) {
        // not leak tracked: the caller of a client does not close a response that was read whole
        CloseableByteBody body = AvailableByteArrayBody.create(ReadBufferFactory.getUntrackedJdkFactory().adapt(bytes));
        RedecodedResponse<B> response = new RedecodedResponse<>(received, body, withHeaders);
        MutableHttpResponse<?> mutable = MutableByteBodyHttpResponse.of(response);
        response.headers = mutable.getHeaders();
        response.current = withHeaders.apply(response.headers);
        return mutable;
    }

    private synchronized HttpResponse<B> current() {
        String contentType = headers.get(HttpHeaders.CONTENT_TYPE);
        if (!Objects.equals(contentType, currentContentType)) {
            current = withHeaders.apply(headers);
            currentContentType = contentType;
        }
        return current;
    }

    @Override
    public Optional<B> getBody() {
        return current().getBody();
    }

    @Override
    public <T> Optional<T> getBody(Class<T> type) {
        return current().getBody(type);
    }

    @Override
    public <T> Optional<T> getBody(Argument<T> type) {
        return current().getBody(type);
    }

    @Override
    public <T> Optional<T> getBody(ArgumentConversionContext<T> conversionContext) {
        return current().getBody(conversionContext);
    }

    @Override
    public boolean hasByteBody() {
        return true;
    }

    @Override
    public ByteBody byteBody() {
        return bytes;
    }

    @Override
    public void close() {
        bytes.close();
    }

    @Override
    public int code() {
        return received.code();
    }

    @Override
    public String reason() {
        return received.reason();
    }

    @Override
    public HttpHeaders getHeaders() {
        return received.getHeaders();
    }

    @Override
    public MutableConvertibleValues<Object> getAttributes() {
        return received.getAttributes();
    }
}
