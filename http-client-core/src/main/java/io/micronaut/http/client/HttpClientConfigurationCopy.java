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
package io.micronaut.http.client;

import io.micronaut.http.ssl.SslConfiguration;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;

/**
 * An independent copy of the common client configuration, without configuration binding.
 */
final class HttpClientConfigurationCopy extends HttpClientConfiguration {
    private final ConnectionPoolConfiguration pool;
    private final @Nullable Http2ClientConfiguration http2;
    private final @Nullable WebSocketCompressionConfiguration compression;

    HttpClientConfigurationCopy(HttpClientConfiguration source) {
        super(source);
        setChannelOptions(new LinkedHashMap<>(getChannelOptions()));
        source.getProxyUsername().ifPresent(this::setProxyUsername);
        source.getProxyPassword().ifPresent(this::setProxyPassword);
        setSslConfiguration(SslConfiguration.copyOf(getSslConfiguration()));
        getProxySslConfiguration().ifPresent(ssl -> setProxySslConfiguration(SslConfiguration.copyOf(ssl)));
        pool = new ConnectionPoolConfiguration(source.getConnectionPoolConfiguration());
        Http2ClientConfiguration http2Source = source.getHttp2Configuration();
        http2 = http2Source == null ? null : new Http2ClientConfiguration(http2Source);
        WebSocketCompressionConfiguration compressionSource = source.getWebSocketCompressionConfiguration();
        if (compressionSource == null) {
            compression = null;
        } else {
            compression = new WebSocketCompressionConfiguration();
            compression.setEnabled(compressionSource.isEnabled());
        }
    }

    @Override
    public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
        return pool;
    }

    @Override
    public @Nullable Http2ClientConfiguration getHttp2Configuration() {
        return http2;
    }

    @Override
    public @Nullable WebSocketCompressionConfiguration getWebSocketCompressionConfiguration() {
        return compression;
    }
}
