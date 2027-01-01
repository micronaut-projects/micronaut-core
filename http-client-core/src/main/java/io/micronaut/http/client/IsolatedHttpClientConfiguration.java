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
import io.micronaut.http.HttpVersion;
import io.micronaut.http.ssl.AbstractClientSslConfiguration;
import io.micronaut.http.ssl.ClientSslConfiguration;
import io.micronaut.http.ssl.SslConfiguration;
import io.micronaut.logging.LogLevel;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ThreadFactory;

/**
 * Settings for a client that sends requests outside the application's trust boundary.
 * Only copy transport limits so that new application settings are opt-in here. Every setting
 * but the logger name, which the Netty client builder sets, is fixed once the copy is made, and
 * {@link #getSslConfiguration()} returns a new default SSL configuration on each call and the
 * collection getters return read-only views, so that changing what a getter returns has no
 * effect on the client.
 *
 * @since 5.3.4
 */
@Internal
public final class IsolatedHttpClientConfiguration extends HttpClientConfiguration {
    /**
     * How long a pooled connection stays open without a request when the supplied configuration
     * sets no pool idle timeout: a host the client fetches from once must not keep a connection,
     * and its file descriptor, open for as long as that host wants. The JDK client closes its
     * idle connections after the same time by default.
     */
    static final Duration DEFAULT_POOL_IDLE_TIMEOUT = Duration.ofSeconds(30);
    private static final Logger LOG = LoggerFactory.getLogger(IsolatedHttpClientConfiguration.class);
    private static final List<String> JVM_PROXY_PROPERTIES = List.of("http.proxyHost", "https.proxyHost", "socksProxyHost", "java.net.useSystemProxies");
    private final ConnectionPoolConfiguration pool;
    private final boolean frozen;

    /**
     * @param source The configuration supplying the transport limits
     */
    public IsolatedHttpClientConfiguration(HttpClientConfiguration source) {
        pool = new FrozenPoolConfiguration(source.getConnectionPoolConfiguration());
        setFollowRedirects(false);
        setConnectTimeout(source.getConnectTimeout().orElse(null));
        setConnectTtl(source.getConnectTtl().orElse(null));
        setConnectionPoolIdleTimeout(source.getConnectionPoolIdleTimeout().orElse(DEFAULT_POOL_IDLE_TIMEOUT));
        setReadTimeout(source.getReadTimeout().orElse(null));
        setExpectContinueTimeout(source.getExpectContinueTimeout().orElse(null));
        setReadIdleTimeout(source.getReadIdleTimeout().orElse(null));
        setRequestTimeout(source.getRequestTimeout());
        setHandshakeTimeout(source.getHandshakeTimeout().orElse(null));
        setMaxContentLength(source.getMaxContentLength());
        setMaxHeaderSize(source.getMaxHeaderSize());
        setMaxInitialLineLength(source.getMaxInitialLineLength());
        setMaxChunkSize(source.getMaxChunkSize());
        // the same limit with permits of its own: the client is not one of those that share the limiter of the source
        setMaxConcurrentRequests(source.getMaxConcurrentRequests());
        setDecompressionEnabled(source.isDecompressionEnabled());
        // Netty transport settings: a resolver group bean can resolve without blocking the event
        // loop and check the addresses before the client connects
        setDnsResolutionMode(source.getDnsResolutionMode());
        setAddressResolverGroupName(source.getAddressResolverGroupName());
        setEventLoopGroup(source.getEventLoopGroup());
        // dropping the policy would connect to destinations the caller refuses
        setAddressPolicy(source.getAddressPolicy());
        // diagnostics only: the logger the client logs its requests with
        setLoggerName(source.getLoggerName().orElse(null));
        frozen = true;
        // a proxy the application relies on to filter its requests is not used: say so where it is seen
        String proxyWarning = proxyWarning(source, System.getProperties());
        if (proxyWarning != null) {
            LOG.warn(proxyWarning);
        }
        // ignoring the SSL settings fails closed: the client trusts less, not more
        if (LOG.isDebugEnabled() && ignoredSettings(source).contains("SSL")) {
            LOG.debug("The isolated HTTP client ignores the SSL settings of the supplied configuration");
        }
    }

    /**
     * Describes the proxies an isolated client does not use.
     *
     * @param source           The configuration an isolated client is created from
     * @param systemProperties The system properties of the JVM
     * @return A warning that names the proxy settings the client ignores, or {@code null} if none is set
     */
    static @Nullable String proxyWarning(HttpClientConfiguration source, Properties systemProperties) {
        var proxies = new ArrayList<String>(2);
        if (ignoredSettings(source).contains("proxy")) {
            proxies.add("the proxy settings of the supplied configuration");
        }
        List<String> jvmProperties = JVM_PROXY_PROPERTIES.stream()
            .filter(name -> name.equals("java.net.useSystemProxies")
                ? Boolean.parseBoolean(systemProperties.getProperty(name))
                : systemProperties.getProperty(name) != null)
            .toList();
        if (!jvmProperties.isEmpty()) {
            proxies.add("the JVM proxy properties (" + String.join(", ", jvmProperties) + ")");
        }
        if (proxies.isEmpty()) {
            return null;
        }
        return "The isolated HTTP client connects directly, without " + String.join(" or ", proxies)
            + ": a proxy that filters outbound requests does not see its requests";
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

    /**
     * @return The failure of a change to the settings of an isolated client
     */
    static UnsupportedOperationException rejected() {
        return new UnsupportedOperationException("The settings of an isolated HTTP client cannot be changed");
    }

    /**
     * Rejects changes once the constructor has copied the settings. The setters the constructor
     * does not call reject every change.
     */
    private void checkNotFrozen() {
        if (frozen) {
            throw rejected();
        }
    }

    @Override
    @Deprecated
    @SuppressWarnings("deprecation")
    public void setHttpVersion(HttpVersion httpVersion) {
        throw rejected();
    }

    @Override
    public void setLogLevel(@Nullable LogLevel logLevel) {
        throw rejected();
    }

    @Override
    public void setEventLoopGroup(String eventLoopGroup) {
        checkNotFrozen();
        super.setEventLoopGroup(eventLoopGroup);
    }

    @Override
    public void setSslConfiguration(SslConfiguration sslConfiguration) {
        throw rejected();
    }

    @Override
    public void setBufferErrorBodyForStreaming(boolean bufferErrorBodyForStreaming) {
        throw rejected();
    }

    @Override
    public void setExceptionOnErrorStatus(boolean exceptionOnErrorStatus) {
        throw rejected();
    }

    @Override
    public void setDecompressionEnabled(boolean decompressionEnabled) {
        checkNotFrozen();
        super.setDecompressionEnabled(decompressionEnabled);
    }

    @Override
    public void setFollowAltSvc(boolean followAltSvc) {
        throw rejected();
    }

    @Override
    public void setFollowAltSvcOtherHosts(boolean followAltSvcOtherHosts) {
        throw rejected();
    }

    @Override
    public void setFollowRedirects(boolean followRedirects) {
        checkNotFrozen();
        super.setFollowRedirects(followRedirects);
    }

    @Override
    public void setRedirectAlwaysFilteredHeaders(Set<String> redirectAlwaysFilteredHeaders) {
        throw rejected();
    }

    @Override
    public void setRedirectAdditionalNonPreserveBodyFilteredHeaders(Set<String> redirectAdditionalNonPreserveBodyFilteredHeaders) {
        throw rejected();
    }

    @Override
    public void setRedirectCrossOriginFilteredHeaders(Set<String> redirectCrossOriginFilteredHeaders) {
        throw rejected();
    }

    @Override
    public void setMaxRedirects(int maxRedirects) {
        throw rejected();
    }

    @Override
    public void setDefaultCharset(Charset defaultCharset) {
        throw rejected();
    }

    @Override
    public void setChannelOptions(Map<String, Object> channelOptions) {
        throw rejected();
    }

    @Override
    public void setRequestTimeout(@Nullable Duration requestTimeout) {
        checkNotFrozen();
        super.setRequestTimeout(requestTimeout);
    }

    @Override
    public void setShutdownQuietPeriod(@Nullable Duration shutdownQuietPeriod) {
        throw rejected();
    }

    @Override
    public void setShutdownTimeout(@Nullable Duration shutdownTimeout) {
        throw rejected();
    }

    @Override
    public void setReadTimeout(@Nullable Duration readTimeout) {
        checkNotFrozen();
        super.setReadTimeout(readTimeout);
    }

    @Override
    public void setExpectContinueTimeout(@Nullable Duration expectContinueTimeout) {
        checkNotFrozen();
        super.setExpectContinueTimeout(expectContinueTimeout);
    }

    @Override
    public void setHandshakeTimeout(@Nullable Duration handshakeTimeout) {
        checkNotFrozen();
        super.setHandshakeTimeout(handshakeTimeout);
    }

    @Override
    public void setReadIdleTimeout(@Nullable Duration readIdleTimeout) {
        checkNotFrozen();
        super.setReadIdleTimeout(readIdleTimeout);
    }

    @Override
    public void setConnectionPoolIdleTimeout(@Nullable Duration connectionPoolIdleTimeout) {
        checkNotFrozen();
        super.setConnectionPoolIdleTimeout(connectionPoolIdleTimeout);
    }

    @Override
    public void setConnectTimeout(@Nullable Duration connectTimeout) {
        checkNotFrozen();
        super.setConnectTimeout(connectTimeout);
    }

    @Override
    public void setConnectTtl(@Nullable Duration connectTtl) {
        checkNotFrozen();
        super.setConnectTtl(connectTtl);
    }

    @Override
    public void setNumOfThreads(@Nullable Integer numOfThreads) {
        throw rejected();
    }

    @Override
    public void setThreadFactory(@Nullable Class<? extends ThreadFactory> threadFactory) {
        throw rejected();
    }

    @Override
    public void setMaxContentLength(int maxContentLength) {
        checkNotFrozen();
        super.setMaxContentLength(maxContentLength);
    }

    @Override
    public void setMaxHeaderSize(int maxHeaderSize) {
        checkNotFrozen();
        super.setMaxHeaderSize(maxHeaderSize);
    }

    @Override
    public void setMaxInitialLineLength(int maxInitialLineLength) {
        checkNotFrozen();
        super.setMaxInitialLineLength(maxInitialLineLength);
    }

    @Override
    public void setMaxChunkSize(int maxChunkSize) {
        checkNotFrozen();
        super.setMaxChunkSize(maxChunkSize);
    }

    @Override
    public void setMaxConcurrentRequests(int maxConcurrentRequests) {
        checkNotFrozen();
        super.setMaxConcurrentRequests(maxConcurrentRequests);
    }

    @Override
    public void setProxyType(Proxy.Type proxyType) {
        throw rejected();
    }

    @Override
    public void setProxyAddress(@Nullable SocketAddress proxyAddress) {
        throw rejected();
    }

    @Override
    public void setProxyUsername(String proxyUsername) {
        throw rejected();
    }

    @Override
    public void setProxyPassword(String proxyPassword) {
        throw rejected();
    }

    @Override
    public void setProxyMode(HttpProxyMode proxyMode) {
        throw rejected();
    }

    @Override
    public void setProxySslConfiguration(@Nullable SslConfiguration proxySslConfiguration) {
        throw rejected();
    }

    @Override
    public void setProxySelector(@Nullable ProxySelector proxySelector) {
        throw rejected();
    }

    @Override
    public void setPlaintextMode(HttpVersionSelection.PlaintextMode plaintextMode) {
        throw rejected();
    }

    @Override
    public void setAlpnModes(List<String> alpnModes) {
        throw rejected();
    }

    @Override
    public void setAllowBlockEventLoop(boolean allowBlockEventLoop) {
        throw rejected();
    }

    @Override
    public void setBlockingCallerStackTrace(boolean blockingCallerStackTrace) {
        throw rejected();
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
    public void setAddressPolicy(@Nullable HttpClientAddressPolicy addressPolicy) {
        checkNotFrozen();
        super.setAddressPolicy(addressPolicy);
    }

    @Override
    public void setPcapLoggingPathPattern(@Nullable String pcapLoggingPathPattern) {
        throw rejected();
    }

    /**
     * @return A new default client SSL configuration: the platform trust store, hostname
     * verification and no client certificate
     */
    @Override
    public SslConfiguration getSslConfiguration() {
        return new ClientSslConfiguration();
    }

    @Override
    public Set<String> getRedirectAlwaysFilteredHeaders() {
        return Collections.unmodifiableSet(super.getRedirectAlwaysFilteredHeaders());
    }

    @Override
    public Set<String> getRedirectAdditionalNonPreserveBodyFilteredHeaders() {
        return Collections.unmodifiableSet(super.getRedirectAdditionalNonPreserveBodyFilteredHeaders());
    }

    @Override
    public Set<String> getRedirectCrossOriginFilteredHeaders() {
        return Collections.unmodifiableSet(super.getRedirectCrossOriginFilteredHeaders());
    }

    @Override
    public List<String> getAlpnModes() {
        return Collections.unmodifiableList(super.getAlpnModes());
    }

    @Override
    public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
        return pool;
    }

    /**
     * The pool settings of an isolated client, fixed once copied.
     */
    private static final class FrozenPoolConfiguration extends ConnectionPoolConfiguration {
        private final boolean frozen;

        FrozenPoolConfiguration(ConnectionPoolConfiguration source) {
            super(source);
            // the legacy pool keeps the pool of every origin it connected to until the client
            // closes, and the origins of an isolated client are chosen by untrusted input
            setVersion(PoolVersion.V4_9);
            frozen = true;
        }

        private void checkNotFrozen() {
            if (frozen) {
                throw rejected();
            }
        }

        @Override
        public void setEnabled(boolean enabled) {
            throw rejected();
        }

        @Override
        public void setMaxPendingAcquires(int maxPendingAcquires) {
            throw rejected();
        }

        @Override
        public void setAcquireTimeout(@Nullable Duration acquireTimeout) {
            throw rejected();
        }

        @Override
        public void setMaxPendingConnections(int maxPendingConnections) {
            throw rejected();
        }

        @Override
        public void setMaxConcurrentRequestsPerHttp2Connection(int maxConcurrentRequestsPerHttp2Connection) {
            throw rejected();
        }

        @Override
        public void setMaxConcurrentHttp1Connections(int maxConcurrentHttp1Connections) {
            throw rejected();
        }

        @Override
        public void setMaxConcurrentHttp2Connections(int maxConcurrentHttp2Connections) {
            throw rejected();
        }

        @Override
        public void setConnectionLocality(ConnectionLocality connectionLocality) {
            throw rejected();
        }

        @Override
        public void setVersion(PoolVersion version) {
            checkNotFrozen();
            super.setVersion(version);
        }
    }
}
