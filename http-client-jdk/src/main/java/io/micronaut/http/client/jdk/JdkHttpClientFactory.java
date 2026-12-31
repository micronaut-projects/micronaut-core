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
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.ContextlessMessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyReader;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.body.WritableBodyWriter;
import io.micronaut.http.client.AbstractHttpClientFactory;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.IsolatedHttpClientConfiguration;
import io.micronaut.http.client.internal.IsolatedClientSupport;
import io.micronaut.http.client.internal.ReadOnlyMessageBodyHandlerRegistry;
import io.micronaut.http.codec.MediaTypeCodecRegistry;
import io.micronaut.http.client.ProxyHttpClient;
import io.micronaut.http.client.ProxyHttpClientFactory;
import io.micronaut.http.client.RawHttpClient;
import io.micronaut.http.client.RawHttpClientFactory;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.body.JsonMessageHandler;
import io.micronaut.json.body.JsonStreamMessageHandler;
import io.micronaut.runtime.ApplicationConfiguration;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Factory to create {@literal java.net.http.*} HTTP Clients.
 * @author Sergio del Amo
 * @since 4.0.0
 */
@Internal
@Experimental
public class JdkHttpClientFactory extends AbstractHttpClientFactory<DefaultJdkHttpClient> implements RawHttpClientFactory, ProxyHttpClientFactory {

    /**
     * The built-in body handlers of the isolated clients created outside an application. They
     * hold no application beans, so the clients share them, read-only.
     */
    private static final Supplier<MessageBodyHandlerRegistry> ISOLATED_HANDLER_REGISTRY =
        SupplierUtil.memoized(() -> new ReadOnlyMessageBodyHandlerRegistry(createDefaultMessageBodyHandlerRegistry(IsolatedClientSupport.defaultJsonMapper())));

    public JdkHttpClientFactory() {
        // the handlers of the regular clients need a JSON mapper, which isolated clients do without:
        // create them on first use, so that this factory loads without one
        super(null, new LazyMessageBodyHandlerRegistry(), ConversionService.SHARED);
    }

    @Override
    protected DefaultJdkHttpClient createHttpClient(@Nullable URI uri) {
        return new DefaultJdkHttpClient(uri, conversionService);
    }

    @Override
    protected DefaultJdkHttpClient createHttpClient(@Nullable URI uri, HttpClientConfiguration configuration) {
        return new DefaultJdkHttpClient(uri, configuration, mediaTypeCodecRegistry, messageBodyHandlerRegistry, conversionService);
    }

    @Override
    @SuppressWarnings("deprecation") // the codec registry, which an isolated client leaves empty
    public HttpClient createIsolatedClient(HttpClientConfiguration configuration) {
        // as DefaultJdkHttpClientRegistry#createIsolatedClient, without the application's JSON mapper
        return new DefaultJdkHttpClient(null, new IsolatedHttpClientConfiguration(configuration),
            MediaTypeCodecRegistry.of(), ISOLATED_HANDLER_REGISTRY.get(), ConversionService.SHARED);
    }


    public static MessageBodyHandlerRegistry createDefaultMessageBodyHandlerRegistry() {
        return createDefaultMessageBodyHandlerRegistry(JsonMapper.createDefault());
    }

    /**
     * Create a registry of the built-in body handlers, without the application's handler beans.
     *
     * @param mapper The mapper for JSON bodies, or {@code null} to support no JSON bodies
     * @return The registry
     */
    static MessageBodyHandlerRegistry createDefaultMessageBodyHandlerRegistry(@Nullable JsonMapper mapper) {
        ApplicationConfiguration applicationConfiguration = new ApplicationConfiguration();
        ContextlessMessageBodyHandlerRegistry registry = new ContextlessMessageBodyHandlerRegistry(
            applicationConfiguration,
            ByteArrayBufferFactory.INSTANCE,
            new WritableBodyWriter(applicationConfiguration)
        );
        if (mapper == null) {
            return registry;
        }
        registry.add(MediaType.APPLICATION_JSON_TYPE, new JsonMessageHandler<>(mapper));
        registry.add(MediaType.APPLICATION_JSON_STREAM_TYPE, new JsonStreamMessageHandler<>(mapper));
        return registry;
    }

    @Override
    public RawHttpClient createRawClient(@Nullable URI url, HttpClientConfiguration configuration) {
        return new JdkRawHttpClient(createHttpClient(url, configuration));
    }

    @Override
    public ProxyHttpClient createProxyClient(@Nullable URL url) {
        return new JdkRawHttpClient(createHttpClient(toUri(url)));
    }

    @Override
    public ProxyHttpClient createProxyClient(@Nullable URL url, HttpClientConfiguration configuration) {
        return new JdkRawHttpClient(createHttpClient(toUri(url), configuration));
    }

    private static @Nullable URI toUri(@Nullable URL url) {
        if (url == null) {
            return null;
        }
        try {
            return url.toURI();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid URL: " + url, e);
        }
    }

    /**
     * The built-in body handlers of the regular clients, created on first use.
     */
    private static final class LazyMessageBodyHandlerRegistry implements MessageBodyHandlerRegistry {
        private final Supplier<MessageBodyHandlerRegistry> delegate =
            SupplierUtil.memoized(JdkHttpClientFactory::createDefaultMessageBodyHandlerRegistry);

        @Override
        public <T> Optional<MessageBodyReader<T>> findReader(Argument<T> type, @Nullable List<MediaType> mediaType) {
            return delegate.get().findReader(type, mediaType);
        }

        @Override
        public <T> Optional<MessageBodyWriter<T>> findWriter(Argument<T> type, List<MediaType> mediaType) {
            return delegate.get().findWriter(type, mediaType);
        }
    }
}
