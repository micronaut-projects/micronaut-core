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

import io.micronaut.core.annotation.Internal;

/**
 * Settings for a client that sends requests outside the application's trust boundary.
 * Only copy transport limits so that new application settings are opt-in here.
 *
 * @since 5.3.3
 */
@Internal
public final class IsolatedHttpClientConfiguration extends HttpClientConfiguration {
    private final ConnectionPoolConfiguration pool;

    /**
     * @param source The configuration supplying the transport limits
     */
    public IsolatedHttpClientConfiguration(HttpClientConfiguration source) {
        pool = new ConnectionPoolConfiguration(source.getConnectionPoolConfiguration());
        setFollowRedirects(false);
        setConnectTimeout(source.getConnectTimeout().orElse(null));
        setConnectTtl(source.getConnectTtl().orElse(null));
        setConnectionPoolIdleTimeout(source.getConnectionPoolIdleTimeout().orElse(null));
        setReadTimeout(source.getReadTimeout().orElse(null));
        setExpectContinueTimeout(source.getExpectContinueTimeout().orElse(null));
        setReadIdleTimeout(source.getReadIdleTimeout().orElse(null));
        setRequestTimeout(source.getRequestTimeout());
        setHandshakeTimeout(source.getHandshakeTimeout().orElse(null));
        setMaxContentLength(source.getMaxContentLength());
        setMaxHeaderSize(source.getMaxHeaderSize());
        setMaxInitialLineLength(source.getMaxInitialLineLength());
        setMaxChunkSize(source.getMaxChunkSize());
        setDecompressionEnabled(source.isDecompressionEnabled());
    }

    @Override
    public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
        return pool;
    }
}
