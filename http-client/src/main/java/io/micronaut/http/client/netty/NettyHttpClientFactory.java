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
package io.micronaut.http.client.netty;

import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.bind.DefaultRequestBinderRegistry;
import io.micronaut.http.bind.RequestBinderRegistry;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.client.IsolatedHttpClientConfiguration;
import io.micronaut.http.client.internal.IsolatedClientSupport;
import io.micronaut.http.client.internal.ReadOnlyMessageBodyHandlerRegistry;
import io.micronaut.http.codec.MediaTypeCodecRegistry;
import io.netty.resolver.AddressResolverGroup;
import org.jspecify.annotations.Nullable;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.HttpClientFactory;
import io.micronaut.http.client.ProxyHttpClient;
import io.micronaut.http.client.ProxyHttpClientFactory;
import io.micronaut.http.client.RawHttpClient;
import io.micronaut.http.client.RawHttpClientFactory;
import io.micronaut.http.client.StreamingHttpClient;
import io.micronaut.http.client.StreamingHttpClientFactory;
import io.micronaut.http.client.sse.SseClient;
import io.micronaut.http.client.sse.SseClientFactory;
import io.micronaut.websocket.WebSocketClient;
import io.micronaut.websocket.WebSocketClientFactory;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * A factory to create Netty HTTP clients.
 *
 * @author Sergio del Amo
 * @since 3.0
 */
@Internal
public class NettyHttpClientFactory implements
        HttpClientFactory,
        SseClientFactory,
        ProxyHttpClientFactory,
        StreamingHttpClientFactory,
        WebSocketClientFactory,
        RawHttpClientFactory {

    /**
     * The built-in body handlers and request binders of the isolated clients created outside an
     * application. They hold no application beans, so the clients share them.
     */
    private static final Supplier<MessageBodyHandlerRegistry> ISOLATED_HANDLER_REGISTRY =
        SupplierUtil.memoized(() -> new ReadOnlyMessageBodyHandlerRegistry(
            NettyHttpClient.createDefaultMessageBodyHandlerRegistry(IsolatedClientSupport.defaultJsonMapper())));
    private static final Supplier<RequestBinderRegistry> ISOLATED_BINDER_REGISTRY =
        SupplierUtil.memoized(() -> new DefaultRequestBinderRegistry(ConversionService.SHARED));
    /**
     * The resolver groups of the isolated clients created outside an application, by DNS
     * resolution mode. Their lookup threads are daemons that end when idle, so the groups live
     * as long as the JVM.
     */
    private static final Map<HttpClientConfiguration.DnsResolutionMode, OffloadedAddressResolverGroup> ISOLATED_RESOLVER_GROUPS =
        new ConcurrentHashMap<>(2);

    @Override
    public HttpClient createClient(@Nullable URL url) {
        return createNettyClient(url);
    }

    @Override
    public HttpClient createClient(@Nullable URL url, HttpClientConfiguration configuration) {
        return createNettyClient(url, configuration);
    }

    @Override
    public ProxyHttpClient createProxyClient(@Nullable URL url) {
        return createNettyClient(url);
    }

    @Override
    public ProxyHttpClient createProxyClient(@Nullable URL url, HttpClientConfiguration configuration) {
        return createNettyClient(url, configuration);
    }

    @Override
    public SseClient createSseClient(@Nullable URL url) {
        return createNettyClient(url);
    }

    @Override
    public SseClient createSseClient(@Nullable URL url, HttpClientConfiguration configuration) {
        return createNettyClient(url, configuration);
    }

    @Override
    public StreamingHttpClient createStreamingClient(@Nullable URL url) {
        return createNettyClient(url);
    }

    @Override
    public StreamingHttpClient createStreamingClient(@Nullable URL url, HttpClientConfiguration configuration) {
        return createNettyClient(url, configuration);
    }

    @Override
    public WebSocketClient createWebSocketClient(@Nullable URI uri) {
        return createNettyClient(uri);
    }

    @Override
    public WebSocketClient createWebSocketClient(@Nullable URI uri, HttpClientConfiguration configuration) {
        return createNettyClient(uri, configuration);
    }

    @Override
    public RawHttpClient createRawClient(@Nullable URI url) {
        return createNettyClient(url);
    }

    @Override
    public RawHttpClient createRawClient(@Nullable URI url, HttpClientConfiguration configuration) {
        return createNettyClient(url, configuration);
    }

    @Override
    // the codec registry, which an isolated client leaves empty, and the client, which the caller closes
    @SuppressWarnings({"deprecation", "resource"})
    public HttpClient createIsolatedClient(HttpClientConfiguration configuration) {
        var isolated = new IsolatedHttpClientConfiguration(configuration);
        String resolverGroupName = isolated.getAddressResolverGroupName();
        if (resolverGroupName != null) {
            // the named group may be what checks the resolved addresses: do not connect without it
            throw new ConfigurationException("The address-resolver-group-name setting '" + resolverGroupName
                + "' names a bean, which an isolated HTTP client created outside an application cannot use. "
                + "Use HttpClientRegistry#createIsolatedClient in an application");
        }
        // the client owns its event loops and closes them when it closes
        return DefaultHttpClient.builder()
            .configuration(isolated)
            .codecRegistry(MediaTypeCodecRegistry.of())
            .handlerRegistry(ISOLATED_HANDLER_REGISTRY.get())
            .requestBinderRegistry(ISOLATED_BINDER_REGISTRY.get())
            .resolverGroup(isolatedResolverGroup(isolated.getDnsResolutionMode()))
            .build();
    }

    /**
     * @param mode The DNS resolution mode of an isolated client
     * @return A group that resolves off the event loops, or {@code null} for the NOOP mode, which
     * leaves the resolution to the transport
     */
    @SuppressWarnings("resource") // all isolated clients share the groups, which are never closed
    static @Nullable AddressResolverGroup<?> isolatedResolverGroup(HttpClientConfiguration.DnsResolutionMode mode) {
        return mode == HttpClientConfiguration.DnsResolutionMode.NOOP ? null : ISOLATED_RESOLVER_GROUPS.computeIfAbsent(mode,
            m -> new OffloadedAddressResolverGroup(m == HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN));
    }

    private DefaultHttpClient createNettyClient(@Nullable URL url) {
        try {
            return createNettyClient(url != null ? url.toURI() : null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private DefaultHttpClient createNettyClient(@Nullable URL url, HttpClientConfiguration configuration) {
        try {
            return createNettyClient(url != null ? url.toURI() : null, configuration);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private DefaultHttpClient createNettyClient(@Nullable URI uri) {
        return DefaultHttpClient.builder().uri(uri).build();
    }

    private DefaultHttpClient createNettyClient(@Nullable URI uri, HttpClientConfiguration configuration) {
        return DefaultHttpClient.builder().uri(uri).configuration(configuration).build();
    }
}
