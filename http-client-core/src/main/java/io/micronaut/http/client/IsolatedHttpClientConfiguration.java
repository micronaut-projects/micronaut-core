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
import io.micronaut.http.ssl.AbstractClientSslConfiguration;
import io.micronaut.http.ssl.SslConfiguration;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Settings for a client that sends requests outside the application's trust boundary.
 * Only copy transport limits so that new application settings are opt-in here. The settings
 * that decide where and how the client connects (redirects, Alt-Svc, proxy, SSL and address
 * resolution) cannot be changed once the copy is made.
 *
 * @since 5.3.3
 */
@Internal
public final class IsolatedHttpClientConfiguration extends HttpClientConfiguration {
    private static final Logger LOG = LoggerFactory.getLogger(IsolatedHttpClientConfiguration.class);
    private final ConnectionPoolConfiguration pool;
    private final boolean frozen;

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
        // Netty transport settings: a resolver group bean can resolve without blocking the event
        // loop and check the addresses before the client connects
        setDnsResolutionMode(source.getDnsResolutionMode());
        setAddressResolverGroupName(source.getAddressResolverGroupName());
        setEventLoopGroup(source.getEventLoopGroup());
        // diagnostics only: the logger the client logs its requests with
        setLoggerName(source.getLoggerName().orElse(null));
        frozen = true;
        if (LOG.isDebugEnabled()) {
            List<String> ignored = ignoredSettings(source);
            if (!ignored.isEmpty()) {
                LOG.debug("The isolated HTTP client ignores the {} settings of the supplied configuration", String.join(" and ", ignored));
            }
        }
    }

    /**
     * @param source The configuration an isolated client is created from
     * @return The groups of settings, changed from their defaults, that an isolated client ignores
     */
    static List<String> ignoredSettings(HttpClientConfiguration source) {
        var ignored = new ArrayList<String>(2);
        SslConfiguration ssl = source.getSslConfiguration();
        if (ssl.getKeyStore().getPath().isPresent()
            || ssl.getTrustStore().getPath().isPresent()
            || ssl instanceof AbstractClientSslConfiguration clientSsl
                && (clientSsl.isInsecureTrustAllCertificates() || !clientSsl.isEndpointIdentification())) {
            ignored.add("SSL");
        }
        if (source.getProxyType() != Proxy.Type.DIRECT
            || source.getProxyAddress().isPresent()
            || source.getProxySelector().isPresent()) {
            ignored.add("proxy");
        }
        return ignored;
    }

    private void checkNotFrozen() {
        if (frozen) {
            throw new UnsupportedOperationException("The connection settings of an isolated HTTP client cannot be changed");
        }
    }

    @Override
    public void setFollowRedirects(boolean followRedirects) {
        checkNotFrozen();
        super.setFollowRedirects(followRedirects);
    }

    @Override
    public void setFollowAltSvc(boolean followAltSvc) {
        checkNotFrozen();
        super.setFollowAltSvc(followAltSvc);
    }

    @Override
    public void setFollowAltSvcOtherHosts(boolean followAltSvcOtherHosts) {
        checkNotFrozen();
        super.setFollowAltSvcOtherHosts(followAltSvcOtherHosts);
    }

    @Override
    public void setSslConfiguration(SslConfiguration sslConfiguration) {
        checkNotFrozen();
        super.setSslConfiguration(sslConfiguration);
    }

    @Override
    public void setProxySslConfiguration(@Nullable SslConfiguration proxySslConfiguration) {
        checkNotFrozen();
        super.setProxySslConfiguration(proxySslConfiguration);
    }

    @Override
    public void setProxyType(Proxy.Type proxyType) {
        checkNotFrozen();
        super.setProxyType(proxyType);
    }

    @Override
    public void setProxyAddress(SocketAddress proxyAddress) {
        checkNotFrozen();
        super.setProxyAddress(proxyAddress);
    }

    @Override
    public void setProxyUsername(String proxyUsername) {
        checkNotFrozen();
        super.setProxyUsername(proxyUsername);
    }

    @Override
    public void setProxyPassword(String proxyPassword) {
        checkNotFrozen();
        super.setProxyPassword(proxyPassword);
    }

    @Override
    public void setProxySelector(ProxySelector proxySelector) {
        checkNotFrozen();
        super.setProxySelector(proxySelector);
    }

    @Override
    public void setDnsResolutionMode(DnsResolutionMode dnsResolutionMode) {
        checkNotFrozen();
        super.setDnsResolutionMode(dnsResolutionMode);
    }

    @Override
    public void setAddressResolverGroupName(@Nullable String addressResolverGroupName) {
        checkNotFrozen();
        super.setAddressResolverGroupName(addressResolverGroupName);
    }

    @Override
    public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
        return pool;
    }
}
