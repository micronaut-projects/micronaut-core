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
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.ContextlessMessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.WritableBodyWriter;
import io.micronaut.http.client.AbstractHttpClientFactory;
import io.micronaut.http.client.HttpClientConfiguration;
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

/**
 * Factory to create {@literal java.net.http.*} HTTP Clients.
 * @author Sergio del Amo
 * @since 4.0.0
 */
@Internal
@Experimental
public class JdkHttpClientFactory extends AbstractHttpClientFactory<DefaultJdkHttpClient> implements RawHttpClientFactory, ProxyHttpClientFactory {

    public JdkHttpClientFactory() {
        super(null, createDefaultMessageBodyHandlerRegistry(), ConversionService.SHARED);
    }

    @Override
    protected DefaultJdkHttpClient createHttpClient(@Nullable URI uri) {
        return new DefaultJdkHttpClient(uri, conversionService);
    }

    @Override
    protected DefaultJdkHttpClient createHttpClient(@Nullable URI uri, HttpClientConfiguration configuration) {
        return new DefaultJdkHttpClient(uri, configuration, mediaTypeCodecRegistry, messageBodyHandlerRegistry, conversionService);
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
}
