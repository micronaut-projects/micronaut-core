/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.http.client;

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.client.internal.ProxyResponses;
import org.reactivestreams.Publisher;

import java.net.URL;

/**
 * Interface that allows proxying of HTTP requests in controllers and filters.
 *
 * @author graemerocher
 * @since 2.0.0
 */
public interface ProxyHttpClient {

    /**
     * Proxy the given request and emit the response. This method expects the full absolute URL to be included in the request.
     * If a relative URL is specified then the method will try to resolve the URI for the current server otherwise an exception will be thrown.
     *
     * <p>The emitted response holds the body of the upstream response and, on a pooled
     * connection, the connection. Either relay it, for example by returning it from a filter so
     * that it is written to the client, or pass it to {@link #discard(HttpResponse)}.</p>
     *
     * @param request The request
     * @return A publisher that emits the response, which must be relayed or {@link #discard discarded}
     */
    Publisher<MutableHttpResponse<?>> proxy(HttpRequest<?> request);

    /**
     * Proxy the given request and emit the response. This method expects the full absolute URL to be included in the request.
     * If a relative URL is specified then the method will try to resolve the URI for the current server otherwise an exception will be thrown.
     *
     * <p>The emitted response holds the body of the upstream response and, on a pooled
     * connection, the connection. Either relay it, for example by returning it from a filter so
     * that it is written to the client, or pass it to {@link #discard(HttpResponse)}.</p>
     *
     * @param request The request
     * @param options Further options for the proxy request
     * @return A publisher that emits the response, which must be relayed or {@link #discard discarded}
     * @since 3.5.0
     */
    default Publisher<MutableHttpResponse<?>> proxy(HttpRequest<?> request, ProxyRequestOptions options) {
        if (options.equals(ProxyRequestOptions.getDefault())) {
            return proxy(request);
        } else {
            throw new UnsupportedOperationException("Not implemented");
        }
    }

    /**
     * The client whose responses complete a {@link java.util.concurrent.CompletionStage} instead
     * of being emitted by a publisher. The default implementation adapts the reactive
     * {@code proxy} methods.
     * Closing this view closes the backing client when it is closeable.
     *
     * @return An {@link AsyncProxyHttpClient} backed by this client
     * @since 5.3.0
     */
    @Experimental
    default AsyncProxyHttpClient toAsyncProxy() {
        return new AsyncOverReactiveProxyHttpClient(this);
    }

    /**
     * Discard a response returned by {@link #proxy} that will not be relayed, for example because
     * a filter answers the request itself.
     *
     * <p>Call this method only for a response that is not returned from the filter, and not
     * after the body was handed to something else, such as a subscriber of its bytes or code that
     * keeps a reference-counted body: the body then belongs to that code. Discarding a mutable
     * response again, for example from both a {@code catch} block and a Reactor
     * {@code doOnDiscard} hook, does nothing, since the response forgets its body when it is
     * discarded; the responses {@link #proxy} returns are mutable.</p>
     *
     * <p>A proxied response holds the body of the upstream response until it is written to the
     * client: dropping it unread leaks what it holds, and on a pooled connection can keep the
     * connection busy. This method releases those resources: a body that is
     * {@link io.micronaut.core.io.buffer.ReferenceCounted reference-counted} is released, any
     * other {@link AutoCloseable} body is closed (this method takes ownership of it), and a
     * response that {@link io.micronaut.http.ByteBodyHttpResponse carries bytes} is closed. The
     * Netty client also releases a Netty reference-counted body, such as a Netty buffer that a
     * filter set as the body of the response. It never throws, since the response is dropped
     * anyway: a failure to release is logged at debug level by the logger of the client.</p>
     *
     * <p>What happens to the connection depends on the client: the Netty client drains the rest
     * of a body that is still arriving, up to a limit, so that the connection can be reused, and
     * closes the connection beyond that limit; the JDK client closes the connection of a response
     * whose body was not fully read.</p>
     *
     * <p>This method is experimental and may change in a future release.</p>
     *
     * @param response The response that will not be relayed
     * @since 5.3.3
     */
    @Experimental
    default void discard(HttpResponse<?> response) {
        ProxyResponses.discard(response);
    }

    /**
     * Create a new {@link ProxyHttpClient}.
     * Note that this method should only be used outside the context of a Micronaut application.
     * The returned {@link ProxyHttpClient} is not subject to dependency injection.
     * The creator is responsible for closing the client to avoid leaking connections.
     * Within a Micronaut application use {@link jakarta.inject.Inject} to inject a client instead.
     *
     * @param url The base URL
     * @return The client
     */
    static ProxyHttpClient create(@Nullable URL url) {
        return ProxyHttpClientFactoryResolver.getFactory().createProxyClient(url);
    }

    /**
     * Create a new {@link ProxyHttpClient} with the specified configuration. Note that this method should only be used
     * outside the context of an application. Within Micronaut use {@link jakarta.inject.Inject} to inject a client instead
     *
     * @param url The base URL
     * @param configuration the client configuration
     * @return The client
     * @since 2.2.0
     */
    static ProxyHttpClient create(@Nullable URL url, HttpClientConfiguration configuration) {
        return ProxyHttpClientFactoryResolver.getFactory().createProxyClient(url, configuration);
    }
}
