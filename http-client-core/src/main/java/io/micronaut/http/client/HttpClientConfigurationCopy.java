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

import io.micronaut.http.HttpVersion;
import io.micronaut.http.ssl.SslConfiguration;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.OptionalInt;

/**
 * An independent copy of the common client configuration, without configuration binding.
 */
final class HttpClientConfigurationCopy extends HttpClientConfiguration {
    private final ConnectionPoolConfiguration pool;
    private final @Nullable Http2ClientConfiguration http2;
    private final @Nullable WebSocketCompressionConfiguration compression;
    // The inherited setter ignores null, so it cannot copy a version that a getter override hides.
    private @Nullable HttpVersion httpVersion;

    @SuppressWarnings("deprecation")
    HttpClientConfigurationCopy(HttpClientConfiguration source) {
        // Preserve the explicit proxy credentials and the legacy copy constructor's defaults.
        // Never promote credentials resolved from system properties to explicit settings.
        super(source);
        setChannelOptions(new LinkedHashMap<>(source.getChannelOptions()));
        OptionalInt numOfThreads = source.getNumOfThreads();
        setNumOfThreads(numOfThreads.isPresent() ? numOfThreads.getAsInt() : null);
        setThreadFactory(source.getThreadFactory().orElse(null));
        setConnectTimeout(source.getConnectTimeout().orElse(null));
        setConnectTtl(source.getConnectTtl().orElse(null));
        setRequestTimeout(source.getRequestTimeout());
        setReadTimeout(source.getReadTimeout().orElse(null));
        setReadIdleTimeout(source.getReadIdleTimeout().orElse(null));
        setConnectionPoolIdleTimeout(source.getConnectionPoolIdleTimeout().orElse(null));
        setExpectContinueTimeout(source.getExpectContinueTimeout().orElse(null));
        setHandshakeTimeout(source.getHandshakeTimeout().orElse(null));
        setShutdownTimeout(source.getShutdownTimeout().orElse(null));
        setShutdownQuietPeriod(source.getShutdownQuietPeriod().orElse(null));
        setMaxContentLength(source.getMaxContentLength());
        setMaxHeaderSize(source.getMaxHeaderSize());
        setMaxInitialLineLength(source.getMaxInitialLineLength());
        setMaxChunkSize(source.getMaxChunkSize());
        setFollowRedirects(source.isFollowRedirects());
        setMaxRedirects(source.getMaxRedirects());
        setRedirectAlwaysFilteredHeaders(source.getRedirectAlwaysFilteredHeaders());
        setRedirectAdditionalNonPreserveBodyFilteredHeaders(source.getRedirectAdditionalNonPreserveBodyFilteredHeaders());
        setRedirectCrossOriginFilteredHeaders(source.getRedirectCrossOriginFilteredHeaders());
        setFollowAltSvc(source.isFollowAltSvc());
        setFollowAltSvcOtherHosts(source.isFollowAltSvcOtherHosts());
        setBufferErrorBodyForStreaming(source.isBufferErrorBodyForStreaming());
        setExceptionOnErrorStatus(source.isExceptionOnErrorStatus());
        setDecompressionEnabled(source.isDecompressionEnabled());
        setDefaultCharset(source.getDefaultCharset());
        setEventLoopGroup(source.getEventLoopGroup());
        setAllowBlockEventLoop(source.isAllowBlockEventLoop());
        setBlockingCallerStackTrace(source.isBlockingCallerStackTrace());
        setLoggerName(source.getLoggerName().orElse(null));
        setLogLevel(source.getLogLevel().orElse(null));
        httpVersion = source.getHttpVersion();
        setPlaintextMode(source.getPlaintextMode());
        setAlpnModes(new ArrayList<>(source.getAlpnModes()));
        setDnsResolutionMode(source.getDnsResolutionMode());
        setAddressResolverGroupName(source.getAddressResolverGroupName());
        setProxyType(source.getProxyType());
        setProxyAddress(source.getProxyAddress().orElse(null));
        setProxySelector(source.getProxySelector().orElse(null));
        setSslConfiguration(SslConfiguration.copyOf(source.getSslConfiguration()));
        setProxySslConfiguration(source.getProxySslConfiguration().map(SslConfiguration::copyOf).orElse(null));
        setPcapLoggingPathPattern(source.getPcapLoggingPathPattern());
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
    @Deprecated
    public @Nullable HttpVersion getHttpVersion() {
        return httpVersion;
    }

    @Override
    @Deprecated
    public void setHttpVersion(HttpVersion httpVersion) {
        if (httpVersion != null) {
            this.httpVersion = httpVersion;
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
