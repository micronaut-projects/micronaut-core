/*
 * Copyright 2017-2024 original authors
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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MutableHttpRequestWrapper;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.client.RawRequestCookies;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.netty.NettyHttpRequestBuilder;
import io.netty.handler.codec.http.HttpRequest;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;

import java.io.Closeable;

/**
 * This is a combination of a {@link HttpRequest} with a {@link ByteBody}. It implements
 * {@link MutableHttpRequest} so that it can be used unchanged in the client,
 * {@link NettyHttpRequestBuilder} so that the bytes are
 *
 * @param <B> The body type, mostly unused
 * @since 4.8.0
 */
@NullUnmarked
@Internal
final class RawHttpRequestWrapper<B> extends MutableHttpRequestWrapper<B> implements MutableHttpRequest<B>, ServerHttpRequest<B>, Closeable {
    private final CloseableByteBody byteBody;

    public RawHttpRequestWrapper(ConversionService conversionService, MutableHttpRequest<B> delegate, CloseableByteBody byteBody) {
        super(conversionService, delegate);
        this.byteBody = byteBody;
    }

    @Override
    public ByteBody byteBody() {
        return byteBody;
    }

    @Override
    public <T> MutableHttpRequest<T> body(@Nullable T body) {
        throw new UnsupportedOperationException("Changing the body of raw requests is currently not supported");
    }

    @Override
    public MutableHttpRequest<B> cookie(Cookie cookie) {
        // the raw request is sent with the headers of the wrapped request: a cookie a client
        // filter adds goes to its Cookie header, like for a client request
        RawRequestCookies.addCookie(getHeaders(), cookie);
        return this;
    }

    /**
     * Release the body, unless it is claimed already. A body is not thread-safe: the exchange can
     * be cancelled while another thread claims the body, so the claim holds the monitor of this
     * request too.
     */
    @Override
    public synchronized void close() {
        byteBody.close();
    }
}
