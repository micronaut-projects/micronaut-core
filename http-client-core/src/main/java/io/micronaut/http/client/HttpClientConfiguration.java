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

import io.micronaut.context.env.CachedEnvironment;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.NextMajorVersion;
import io.micronaut.http.HttpHeaders;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.micronaut.core.convert.format.ReadableBytes;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.core.util.Toggleable;
import io.micronaut.http.HttpVersion;
import io.micronaut.http.client.exceptions.ConcurrencyLimitExceededException;
import io.micronaut.http.client.limit.ClientConcurrencyLimiter;
import io.micronaut.http.ssl.ClientSslConfiguration;
import io.micronaut.http.ssl.SslConfiguration;
import io.micronaut.logging.LogLevel;
import io.micronaut.runtime.ApplicationConfiguration;

import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ThreadFactory;

/**
 * Configuration for the {@link HttpClient}.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public abstract class HttpClientConfiguration {

    /**
     * The default read timeout in seconds.
     */
    @SuppressWarnings("WeakerAccess")
    public static final long DEFAULT_READ_TIMEOUT_SECONDS = 10;

    /**
     * The default time to wait for {@code 100 Continue} before sending the body anyway, in seconds.
     *
     * @since 5.3.0
     */
    public static final long DEFAULT_EXPECT_CONTINUE_TIMEOUT_SECONDS = 1;

    /**
     * The default read idle timeout in minutes.
     */
    @SuppressWarnings("WeakerAccess")
    public static final long DEFAULT_READ_IDLE_TIMEOUT_MINUTES = 5;

    /**
     * The default pool idle timeout in seconds. A pooled connection that has had no request for
     * this time is closed.
     */
    @SuppressWarnings("WeakerAccess")
    public static final long DEFAULT_CONNECTION_POOL_IDLE_TIMEOUT_SECONDS = 60;

    /**
     * The default shutdown timeout in millis.
     */
    @SuppressWarnings("WeakerAccess")
    public static final long DEFAULT_SHUTDOWN_QUIET_PERIOD_MILLISECONDS = 1;

    /**
     * The default shutdown timeout in millis.
     */
    @SuppressWarnings("WeakerAccess")
    public static final long DEFAULT_SHUTDOWN_TIMEOUT_MILLISECONDS = 100;

    /**
     * The default max content length in bytes.
     */
    @SuppressWarnings("WeakerAccess")
    public static final int DEFAULT_MAX_CONTENT_LENGTH = 1024 * 1024 * 10; // 10MiB;

    /**
     * The default max header size in bytes.
     */
    @SuppressWarnings("WeakerAccess")
    public static final int DEFAULT_MAX_HEADER_SIZE = 8192;

    /**
     * The default max initial line length for HTTP client codec in bytes.
     */
    @SuppressWarnings("WeakerAccess")
    public static final int DEFAULT_MAX_INITIAL_LINE_LENGTH = 4096;

    /**
     * The default max chunk size for HTTP client codec in bytes.
     */
    @SuppressWarnings("WeakerAccess")
    public static final int DEFAULT_MAX_CHUNK_SIZE = 8192;

    /**
     * The default follow redirects value.
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_FOLLOW_REDIRECTS = true;

    /**
     * The default maximum number of redirects to follow.
     */
    @SuppressWarnings("WeakerAccess")
    public static final int DEFAULT_MAX_REDIRECTS = 5;

    /**
     * The default value.
     */
    public static final boolean DEFAULT_EXCEPTION_ON_ERROR_STATUS = true;

    /**
     * The default buffer error body for streaming value.
     */
    public static final boolean DEFAULT_BUFFER_ERROR_BODY_FOR_STREAMING = false;

    /**
     * The default value.
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_ALLOW_BLOCK_EVENT_LOOP = false;

    /**
     * The default value for {@link #isBlockingCallerStackTrace()}.
     *
     * @since 5.3.0
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_BLOCKING_CALLER_STACK_TRACE = false;

    /**
     * The default value.
     */
    @SuppressWarnings("WeakerAccess")
    public static final DnsResolutionMode DEFAULT_DNS_RESOLUTION_MODE = DnsResolutionMode.DEFAULT;

    /**
     * The default value for {@link #isFollowAltSvc()}.
     *
     * @since 5.3.0
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_FOLLOW_ALT_SVC = false;

    /**
     * The default value for {@link #isFollowAltSvcOtherHosts()}.
     *
     * @since 5.3.0
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_FOLLOW_ALT_SVC_OTHER_HOSTS = false;

    private static final Logger LOG = LoggerFactory.getLogger(HttpClientConfiguration.class);

    private Map<String, Object> channelOptions = Collections.emptyMap();

    private @Nullable Integer numOfThreads = null;

    /**
     * The thread factory to use for creating threads.
     */
    @Nullable
    private Class<? extends ThreadFactory> threadFactory;

    @Nullable
    private Duration connectTimeout;

    @Nullable
    private Duration connectTtl;

    @Nullable
    private Duration readTimeout = Duration.ofSeconds(DEFAULT_READ_TIMEOUT_SECONDS);

    @Nullable
    private Duration expectContinueTimeout = Duration.ofSeconds(DEFAULT_EXPECT_CONTINUE_TIMEOUT_SECONDS);

    @Nullable
    private Duration handshakeTimeout;

    @Nullable
    private Duration requestTimeout = null;

    @Nullable
    private Duration readIdleTimeout = Duration.of(DEFAULT_READ_IDLE_TIMEOUT_MINUTES, ChronoUnit.MINUTES);

    @Nullable
    private Duration connectionPoolIdleTimeout = Duration.ofSeconds(DEFAULT_CONNECTION_POOL_IDLE_TIMEOUT_SECONDS);

    @Nullable
    private Duration shutdownQuietPeriod = Duration.ofMillis(DEFAULT_SHUTDOWN_QUIET_PERIOD_MILLISECONDS);

    @Nullable
    private Duration shutdownTimeout = Duration.ofMillis(DEFAULT_SHUTDOWN_TIMEOUT_MILLISECONDS);

    private int maxConcurrentRequests;

    @Nullable
    private ClientConcurrencyLimiter concurrencyLimiter;

    private boolean concurrencyLimitUsed;

    /** Guards the limit and its limiter; a private monitor, not that of this public bean. */
    private final Object concurrencyLimitLock = new Object();

    private int maxContentLength = DEFAULT_MAX_CONTENT_LENGTH;

    private int maxHeaderSize = DEFAULT_MAX_HEADER_SIZE;

    private int maxInitialLineLength = DEFAULT_MAX_INITIAL_LINE_LENGTH;

    private int maxChunkSize = DEFAULT_MAX_CHUNK_SIZE;

    private Proxy.Type proxyType = Proxy.Type.DIRECT;

    private @Nullable SocketAddress proxyAddress;

    private @Nullable String proxyUsername;

    private @Nullable String proxyPassword;

    private @Nullable ProxySelector proxySelector;

    private @Nullable SslConfiguration proxySslConfiguration;

    private HttpProxyMode proxyMode = HttpProxyMode.TUNNEL;

    private Charset defaultCharset = StandardCharsets.UTF_8;

    private boolean followRedirects = DEFAULT_FOLLOW_REDIRECTS;

    private Set<String> redirectAlwaysFilteredHeaders = new LinkedHashSet<>(Set.of(
        HttpHeaders.HOST,
        HttpHeaders.CONNECTION
    ));

    private Set<String> redirectAdditionalNonPreserveBodyFilteredHeaders = new LinkedHashSet<>(Set.of(
        HttpHeaders.CONTENT_LENGTH,
        HttpHeaders.CONTENT_TYPE,
        HttpHeaders.TRANSFER_ENCODING
    ));

    private Set<String> redirectCrossOriginFilteredHeaders = new LinkedHashSet<>(Set.of(
        HttpHeaders.AUTHORIZATION,
        HttpHeaders.PROXY_AUTHORIZATION,
        HttpHeaders.COOKIE
    ));

    private int maxRedirects = DEFAULT_MAX_REDIRECTS;

    private boolean exceptionOnErrorStatus = DEFAULT_EXCEPTION_ON_ERROR_STATUS;
    private boolean bufferErrorBodyForStreaming = DEFAULT_BUFFER_ERROR_BODY_FOR_STREAMING;
    private boolean decompressionEnabled = true;
    private boolean followAltSvc = DEFAULT_FOLLOW_ALT_SVC;
    private boolean followAltSvcOtherHosts = DEFAULT_FOLLOW_ALT_SVC_OTHER_HOSTS;

    private SslConfiguration sslConfiguration = new ClientSslConfiguration();

    private @Nullable String loggerName;

    private String eventLoopGroup = "default";

    @Deprecated
    @Nullable
    private HttpVersion httpVersion = null;

    private HttpVersionSelection.PlaintextMode plaintextMode = HttpVersionSelection.PlaintextMode.HTTP_1;

    private List<String> alpnModes = Arrays.asList(
        HttpVersionSelection.ALPN_HTTP_2,
        HttpVersionSelection.ALPN_HTTP_1
    );

    @Nullable
    private LogLevel logLevel;

    private boolean allowBlockEventLoop = DEFAULT_ALLOW_BLOCK_EVENT_LOOP;

    private boolean blockingCallerStackTrace = DEFAULT_BLOCKING_CALLER_STACK_TRACE;

    private DnsResolutionMode dnsResolutionMode = DEFAULT_DNS_RESOLUTION_MODE;

    private @Nullable String addressResolverGroupName = null;
    private @Nullable HttpClientAddressPolicy addressPolicy;

    private @Nullable String pcapLoggingPathPattern = null;

    /**
     * Default constructor.
     */
    public HttpClientConfiguration() {
    }

    /**
     * @param applicationConfiguration The application configuration
     */
    public HttpClientConfiguration(@Nullable ApplicationConfiguration applicationConfiguration) {
        if (applicationConfiguration != null) {
            this.defaultCharset = applicationConfiguration.getDefaultCharset();
        }
    }

    /**
     * Copies the top-level settings, for a subclass. Collections and nested objects, such as the
     * channel options and the TLS settings, are shared, not copied, and the pool, HTTP/2 and
     * WebSocket compression settings are not copied. Use {@link #copy()} for an independent copy.
     *
     * @param copy The client configuration to copy settings from
     */
    // the limiter is not copied: a copy has the same limit, with permits of its own
    @SuppressWarnings("CopyConstructorMissesField")
    public HttpClientConfiguration(@Nullable HttpClientConfiguration copy) {
        if (copy != null) {
            this.channelOptions = copy.channelOptions;
            this.numOfThreads = copy.numOfThreads;
            this.connectTimeout = copy.connectTimeout;
            this.connectTtl = copy.connectTtl;
            this.bufferErrorBodyForStreaming = copy.bufferErrorBodyForStreaming;
            this.defaultCharset = copy.defaultCharset;
            this.exceptionOnErrorStatus = copy.exceptionOnErrorStatus;
            this.decompressionEnabled = copy.decompressionEnabled;
            this.followAltSvc = copy.followAltSvc;
            this.followAltSvcOtherHosts = copy.followAltSvcOtherHosts;
            this.eventLoopGroup = copy.eventLoopGroup;
            this.followRedirects = copy.followRedirects;
            this.redirectAlwaysFilteredHeaders = copy.redirectAlwaysFilteredHeaders;
            this.redirectAdditionalNonPreserveBodyFilteredHeaders = copy.redirectAdditionalNonPreserveBodyFilteredHeaders;
            this.redirectCrossOriginFilteredHeaders = copy.redirectCrossOriginFilteredHeaders;
            this.maxRedirects = copy.maxRedirects;
            this.logLevel = copy.logLevel;
            this.loggerName = copy.loggerName;
            this.maxConcurrentRequests = copy.maxConcurrentRequests;
            this.maxContentLength = copy.maxContentLength;
            this.maxHeaderSize = copy.maxHeaderSize;
            this.maxInitialLineLength = copy.maxInitialLineLength;
            this.maxChunkSize = copy.maxChunkSize;
            this.proxyAddress = copy.proxyAddress;
            this.proxyPassword = copy.proxyPassword;
            this.proxySelector = copy.proxySelector;
            this.proxyType = copy.proxyType;
            this.proxyUsername = copy.proxyUsername;
            this.proxySslConfiguration = copy.proxySslConfiguration;
            this.proxyMode = copy.proxyMode;
            this.requestTimeout = copy.requestTimeout;
            this.readIdleTimeout = copy.readIdleTimeout;
            this.connectionPoolIdleTimeout = copy.connectionPoolIdleTimeout;
            this.readTimeout = copy.readTimeout;
            this.expectContinueTimeout = copy.expectContinueTimeout;
            this.handshakeTimeout = copy.handshakeTimeout;
            this.shutdownTimeout = copy.shutdownTimeout;
            this.shutdownQuietPeriod = copy.shutdownQuietPeriod;
            this.sslConfiguration = copy.sslConfiguration;
            this.threadFactory = copy.threadFactory;
            this.httpVersion = copy.httpVersion;
            // these have non-null defaults, so only overwrite them when the source
            // actually carries a value
            if (copy.plaintextMode != null) {
                this.plaintextMode = copy.plaintextMode;
            }
            if (copy.alpnModes != null) {
                this.alpnModes = new ArrayList<>(copy.alpnModes);
            }
            this.allowBlockEventLoop = copy.allowBlockEventLoop;
            this.blockingCallerStackTrace = copy.blockingCallerStackTrace;
            if (copy.dnsResolutionMode != null) {
                this.dnsResolutionMode = copy.dnsResolutionMode;
            }
            this.addressResolverGroupName = copy.addressResolverGroupName;
            this.addressPolicy = copy.addressPolicy;
            this.pcapLoggingPathPattern = copy.pcapLoggingPathPattern;
        }
    }

    /**
     * Returns an independent, mutable copy of the common client settings, for building a
     * programmatic client without changing this configuration. This API is experimental and may
     * change in a future release.
     * <p>
     * The copy has its own connection pool, HTTP/2, WebSocket compression and TLS settings. It
     * shares external objects: the SSL context, hostname verifier and proxy selector. It keeps the
     * thread factory class and the name of the event loop group, not running threads: clients of the
     * same application that name the same group share it, while a client created with
     * {@link HttpClient#create(java.net.URL, HttpClientConfiguration)} starts threads of its own.
     * The copy has the same limit of concurrent requests, but counts its requests separately.
     * The channel options map is copied, but its values are shared, so
     * mutating an option value changes both configurations. Proxy credentials are copied only when
     * set explicitly; credentials from system properties are read by the copy itself, for its own
     * proxy type.
     * <p>
     * The copy is a plain {@code HttpClientConfiguration}: service settings, such as URLs, the
     * context path and health checks, and implementation-specific settings, such as
     * {@code micronaut.http.client.jdk.*}, are not copied. The copy is not bound to configuration,
     * so later configuration changes do not reach it.
     *
     * @return A mutable copy of the HTTP client settings
     * @see #HttpClientConfiguration(HttpClientConfiguration)
     * @since 5.3.4
     */
    @Experimental
    public HttpClientConfiguration copy() {
        return new HttpClientConfigurationCopy(this);
    }

    /**
     * The HTTP version to use. Defaults to {@link HttpVersion#HTTP_1_1}.
     * @return The http version
     * @deprecated There are now separate settings for HTTP and HTTPS connections. To configure
     * HTTP connections (e.g. for h2c), use {@link #plaintextMode}. To configure ALPN, set
     * {@link #alpnModes}.
     */
    @Deprecated
    @Nullable
    public HttpVersion getHttpVersion() {
        return httpVersion;
    }

    /**
     * Sets the HTTP version to use. Defaults to {@link HttpVersion#HTTP_1_1}.
     * @param httpVersion The http version
     * @deprecated There are now separate settings for HTTP and HTTPS connections. To configure
     * HTTP connections (e.g. for h2c), use {@link #plaintextMode}. To configure ALPN, set
     * {@link #alpnModes}.
     */
    @Deprecated
    public void setHttpVersion(HttpVersion httpVersion) {
        if (httpVersion != null) {
            this.httpVersion = httpVersion;
        }
    }

    /**
     * Sets the legacy HTTP version as is. Unlike {@link #setHttpVersion(HttpVersion)}, this also
     * clears it, so that a copy can match a source without one.
     *
     * @param httpVersion The http version, or {@code null} for none
     */
    final void copyHttpVersion(@Nullable HttpVersion httpVersion) {
        this.httpVersion = httpVersion;
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The trace logging level
     */
    public Optional<LogLevel> getLogLevel() {
        return Optional.ofNullable(logLevel);
    }

    /**
     * Sets the level to enable trace logging at. Depending on the implementation this
     * may activate additional handlers. For example in Netty this will activate {@code LoggingHandler} at the given level.
     * @param logLevel The trace logging level
     */
    public void setLogLevel(@Nullable LogLevel logLevel) {
        this.logLevel = logLevel;
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The event loop group to use.
     */
    public String getEventLoopGroup() {
        return eventLoopGroup;
    }

    /**
     * @param eventLoopGroup Sets the event loop group to use for the client.
     */
    public void setEventLoopGroup(String eventLoopGroup) {
        ArgumentUtils.requireNonNull("eventLoopGroup", eventLoopGroup);
        this.eventLoopGroup = eventLoopGroup;
    }

    /**
     * Obtains the connection pool configuration.
     *
     * @return The connection pool configuration.
     */
    public abstract ConnectionPoolConfiguration getConnectionPoolConfiguration();

    /**
     * @return The {@link SslConfiguration} for the client
     */
    public SslConfiguration getSslConfiguration() {
        return sslConfiguration;
    }

    /**
     * Sets the SSL configuration for the client.
     *
     * @param sslConfiguration The SSL configuration
     */
    public void setSslConfiguration(SslConfiguration sslConfiguration) {
        this.sslConfiguration = sslConfiguration;
    }

    /**
     * Obtains the WebSocket compression configuration.
     *
     * @return The WebSocket compression configuration.
     * @since 4.3.0
     */
    @Nullable
    public WebSocketCompressionConfiguration getWebSocketCompressionConfiguration() {
        return null;
    }

    /**
     * Whether the error response body should be buffered for streaming clients when no error type is set,
     * configured by {@code micronaut.http.client.buffer-error-body-for-streaming}.
     *
     * @return Whether the error response body should be buffered for streaming clients when no error type is set
     * @since 5.2.0
     */
    public boolean isBufferErrorBodyForStreaming() {
        return bufferErrorBodyForStreaming;
    }

    /**
     * Sets whether the error response body should be buffered for streaming clients when no error type is set, so
     * that {@code getResponse().getBody(..)} is populated on error. Configured by
     * {@code micronaut.http.client.buffer-error-body-for-streaming}. Default value
     * ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_BUFFER_ERROR_BODY_FOR_STREAMING}), because
     * the error body has no size limit of its own: enabling this holds the whole of it in memory for every
     * streaming request that fails.
     *
     * @param bufferErrorBodyForStreaming Whether the error response body should be buffered for streaming clients
     * @since 5.2.0
     */
    public void setBufferErrorBodyForStreaming(boolean bufferErrorBodyForStreaming) {
        this.bufferErrorBodyForStreaming = bufferErrorBodyForStreaming;
    }

    /**
     * @return Whether redirects should be followed
     */
    public boolean isFollowRedirects() {
        return followRedirects;
    }

    /**
     * @return Whether throwing an exception upon HTTP error status (&gt;= 400) is preferred.
     */
    public boolean isExceptionOnErrorStatus() {
        return exceptionOnErrorStatus;
    }

    /**
     * Sets whether throwing an exception upon HTTP error status (&gt;= 400) is preferred. Default value ({@link io.micronaut.http.client.HttpClientConfiguration#DEFAULT_EXCEPTION_ON_ERROR_STATUS})
     *
     * @param exceptionOnErrorStatus Whether
     */
    public void setExceptionOnErrorStatus(boolean exceptionOnErrorStatus) {
        this.exceptionOnErrorStatus = exceptionOnErrorStatus;
    }

    /**
     * Whether response content decompression is enabled in the Netty HTTP client.
     * When disabled, the client will not add the HttpContentDecompressor to the pipeline
     * and will receive the raw compressed response body and headers (e.g. Content-Encoding).
     * Default: true.
     *
     * @return true if automatic content decompression is enabled
     */
    public boolean isDecompressionEnabled() {
        return decompressionEnabled;
    }

    /**
     * Enable or disable automatic response content decompression in the Netty HTTP client.
     * Disabling this can be useful for proxy or testing scenarios where the compressed payload
     * and Content-Encoding header need to be observed.
     *
     * @param decompressionEnabled true to enable decompression, false to disable it
     */
    public void setDecompressionEnabled(boolean decompressionEnabled) {
        this.decompressionEnabled = decompressionEnabled;
    }

    /**
     * Whether the client follows {@code Alt-Svc} advertisements (RFC 7838) of HTTPS origins to
     * HTTP/3. When enabled, the first requests to an origin go over TCP as usual (HTTP/1.1 or
     * HTTP/2). Once a response advertises an {@code h3} alternative, the client remembers it
     * for the advertised {@code ma} (max age) and sends the following requests to that origin
     * over QUIC. Only alternatives on the host of the origin are used. If the QUIC connection
     * cannot be established within the {@link #getConnectTimeout() connect timeout} (three
     * seconds at most), the request falls back to TCP and the alternative is not used again for
     * a while. Only implemented by
     * the Netty client, and requires the netty HTTP/3 codec on the classpath. Has no effect when
     * the client already uses HTTP/3 for all requests, or when a proxy is used. Default:
     * {@value #DEFAULT_FOLLOW_ALT_SVC}.
     *
     * @return Whether {@code Alt-Svc} advertisements are followed to HTTP/3
     * @since 5.3.0
     */
    public boolean isFollowAltSvc() {
        return followAltSvc;
    }

    /**
     * Whether the client follows {@code Alt-Svc} advertisements (RFC 7838) of HTTPS origins to
     * HTTP/3. Default: {@value #DEFAULT_FOLLOW_ALT_SVC}.
     *
     * @param followAltSvc Whether {@code Alt-Svc} advertisements are followed to HTTP/3
     * @since 5.3.0
     */
    public void setFollowAltSvc(boolean followAltSvc) {
        this.followAltSvc = followAltSvc;
    }

    /**
     * Whether {@code Alt-Svc} alternatives on another host than the origin are used, when
     * {@link #isFollowAltSvc()} is enabled. By default, only alternatives on the host of the
     * origin ({@code h3=":443"}) are used, so that a server cannot make the client resolve other
     * names or send QUIC packets to other addresses, such as internal ones. The TLS handshake
     * with an alternative on another host still authenticates the origin host. Default:
     * {@value #DEFAULT_FOLLOW_ALT_SVC_OTHER_HOSTS}.
     *
     * @return Whether alternatives on other hosts are used
     * @since 5.3.0
     */
    public boolean isFollowAltSvcOtherHosts() {
        return followAltSvcOtherHosts;
    }

    /**
     * Whether {@code Alt-Svc} alternatives on another host than the origin are used. Default:
     * {@value #DEFAULT_FOLLOW_ALT_SVC_OTHER_HOSTS}.
     *
     * @param followAltSvcOtherHosts Whether alternatives on other hosts are used
     * @since 5.3.0
     */
    public void setFollowAltSvcOtherHosts(boolean followAltSvcOtherHosts) {
        this.followAltSvcOtherHosts = followAltSvcOtherHosts;
    }

    /**
     * @return The client-specific logger name if configured
     */
    public Optional<String> getLoggerName() {
        return Optional.ofNullable(loggerName);
    }

    /**
     * Sets the client-specific logger name.
     *
     * @param loggerName The name of the logger.
     */
    public void setLoggerName(@Nullable String loggerName) {
        this.loggerName = loggerName;
    }

    /**
     * Sets whether redirects should be followed. Default value ({@link io.micronaut.http.client.HttpClientConfiguration#DEFAULT_FOLLOW_REDIRECTS}).
     *
     * @param followRedirects Whether redirects should be followed
     */
    public void setFollowRedirects(boolean followRedirects) {
        this.followRedirects = followRedirects;
    }

    /**
     * @return Header names that are always filtered for redirects.
     * By default this includes {@code Host} and {@code Connection}.
     */
    public Set<String> getRedirectAlwaysFilteredHeaders() {
        return Collections.unmodifiableSet(redirectAlwaysFilteredHeaders);
    }

    /**
     * Sets the header names that are always filtered for redirects.
     *
     * @param redirectAlwaysFilteredHeaders The always-filtered redirect header list
     */
    public void setRedirectAlwaysFilteredHeaders(Set<String> redirectAlwaysFilteredHeaders) {
        this.redirectAlwaysFilteredHeaders = redirectAlwaysFilteredHeaders == null ? new LinkedHashSet<>() : new LinkedHashSet<>(redirectAlwaysFilteredHeaders);
    }

    /**
     * @return Additional header names filtered for redirects that do not preserve the request body.
     * These headers are filtered in addition to {@link #getRedirectAlwaysFilteredHeaders()}.
     */
    public Set<String> getRedirectAdditionalNonPreserveBodyFilteredHeaders() {
        return Collections.unmodifiableSet(redirectAdditionalNonPreserveBodyFilteredHeaders);
    }

    /**
     * Sets the additional header names filtered for redirects that do not preserve the request body.
     * These headers are filtered in addition to {@link #getRedirectAlwaysFilteredHeaders()}.
     *
     * @param redirectAdditionalNonPreserveBodyFilteredHeaders The additional non-preserve-body redirect header filter list
     */
    public void setRedirectAdditionalNonPreserveBodyFilteredHeaders(Set<String> redirectAdditionalNonPreserveBodyFilteredHeaders) {
        this.redirectAdditionalNonPreserveBodyFilteredHeaders = redirectAdditionalNonPreserveBodyFilteredHeaders == null ? new LinkedHashSet<>() : new LinkedHashSet<>(redirectAdditionalNonPreserveBodyFilteredHeaders);
    }

    /**
     * @return Header names that are additionally filtered for cross-origin redirects.
     * By default this includes {@code Authorization}, {@code Proxy-Authorization}, and {@code Cookie}.
     * The JDK HTTP client additionally always filters {@code Authorization}, {@code Cookie},
     * {@code Origin} and {@code Referer} for cross-origin redirects.
     */
    public Set<String> getRedirectCrossOriginFilteredHeaders() {
        return Collections.unmodifiableSet(redirectCrossOriginFilteredHeaders);
    }

    /**
     * Sets the header names that are additionally filtered for cross-origin redirects.
     *
     * @param redirectCrossOriginFilteredHeaders The cross-origin redirect header filter list
     */
    public void setRedirectCrossOriginFilteredHeaders(Set<String> redirectCrossOriginFilteredHeaders) {
        this.redirectCrossOriginFilteredHeaders = redirectCrossOriginFilteredHeaders == null ? new LinkedHashSet<>() : new LinkedHashSet<>(redirectCrossOriginFilteredHeaders);
    }

    /**
     * The maximum number of redirects to follow.
     *
     * @return The maximum number of redirects
     */
    public int getMaxRedirects() {
        return maxRedirects;
    }

    /**
     * Sets the maximum number of redirects to follow. Default value ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_MAX_REDIRECTS}).
     *
     * @param maxRedirects The maximum number of redirects
     */
    public void setMaxRedirects(int maxRedirects) {
        this.maxRedirects = maxRedirects;
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The default charset to use
     */
    public Charset getDefaultCharset() {
        return defaultCharset;
    }

    /**
     * Sets the default charset to use. Default value (UTF-8);
     *
     * @param defaultCharset The charset to use
     */
    public void setDefaultCharset(Charset defaultCharset) {
        this.defaultCharset = defaultCharset;
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The Client channel options.
     */
    public Map<String, Object> getChannelOptions() {
        return channelOptions;
    }

    /**
     * @param channelOptions The Client channel options
     */
    public void setChannelOptions(Map<String, Object> channelOptions) {
        this.channelOptions = channelOptions;
    }

    /**
     * @return The default read timeout. Defaults to 10 seconds.
     */
    public Optional<Duration> getReadTimeout() {
        return Optional.ofNullable(readTimeout);
    }

    /**
     * How long a request with {@code Expect: 100-continue} waits for the {@code 100 Continue}
     * response before it sends the body anyway, as RFC 9110 allows: a server that ignores the
     * expectation waits for the body. Empty to wait until the read timeout.
     *
     * @return The time to wait for {@code 100 Continue}. Defaults to 1 second
     * @since 5.3.0
     */
    public Optional<Duration> getExpectContinueTimeout() {
        return Optional.ofNullable(expectContinueTimeout);
    }

    /**
     * The request timeout for non-streaming requests. This is the maximum time until the response
     * must be completely received. Defaults to one second more than read-timeout.
     *
     * @return The request timeout
     * @since 4.6.0
     */
    @Nullable
    @NextMajorVersion("Set a default that isn't just requestTimeout+1 in DefaultHttpClient")
    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    /**
     * The request timeout for non-streaming requests. This is the maximum time until the response
     * must be completely received. Defaults to one second more than read-timeout.
     *
     * @param requestTimeout The request timeout
     */
    public void setRequestTimeout(@Nullable Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    /**
     * For WebSockets, the {@link #getReadTimeout()} method does not apply instead a configurable
     * idle timeout is applied.
     * [available in the Netty HTTP client]
     *
     * @return The default amount of time to allow read operation connections  to remain idle
     */
    @NextMajorVersion("Rename to websocket-idle-timeout")
    public Optional<Duration> getReadIdleTimeout() {
        return Optional.ofNullable(readIdleTimeout);
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The idle timeout for connections in the client connection pool. A connection is
     * closed once it has had no running request for this time, counted from the end of the last
     * request. Defaults to 60 seconds. {@code null}, zero or a negative value disables the
     * timeout.
     */
    public Optional<Duration> getConnectionPoolIdleTimeout() {
        return Optional.ofNullable(connectionPoolIdleTimeout);
    }

    /**
     * @return The default connect timeout. Defaults to Netty default.
     */
    public Optional<Duration> getConnectTimeout() {
        return Optional.ofNullable(connectTimeout);
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The connectTtl.
     */
    public Optional<Duration> getConnectTtl() {
        return Optional.ofNullable(connectTtl);
    }

    /**
     * The amount of quiet period for shutdown.
     * [available in the Netty HTTP client]
     *
     * @return The shutdown timeout
     */
    public Optional<Duration> getShutdownQuietPeriod() {
        return Optional.ofNullable(shutdownQuietPeriod);
    }

    /**
     * The amount of time to wait for shutdown.
     * [available in the Netty HTTP client]
     *
     * @return The shutdown timeout
     */
    public Optional<Duration> getShutdownTimeout() {
        return Optional.ofNullable(shutdownTimeout);
    }

    /**
     * Sets the amount of quiet period for shutdown of client thread pools. Default value ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_SHUTDOWN_QUIET_PERIOD_MILLISECONDS} milliseconds).
     *
     * If a task is submitted during the quiet period, it will be accepted and the quiet period will start over.
     *
     * @param shutdownQuietPeriod The shutdown quiet period
     */
    public void setShutdownQuietPeriod(@Nullable Duration shutdownQuietPeriod) {
        this.shutdownQuietPeriod = shutdownQuietPeriod;
    }

    /**
     * Sets the amount of time to wait for shutdown of client thread pools. Default value ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_SHUTDOWN_TIMEOUT_MILLISECONDS} milliseconds).
     *
     * @param shutdownTimeout The shutdown time
     */
    public void setShutdownTimeout(@Nullable Duration shutdownTimeout) {
        this.shutdownTimeout = shutdownTimeout;
    }

    /**
     * Sets the read timeout. Default value ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_READ_TIMEOUT_SECONDS} seconds).
     *
     * @param readTimeout The read timeout
     */
    public void setReadTimeout(@Nullable Duration readTimeout) {
        this.readTimeout = readTimeout;
    }

    /**
     * Sets how long a request with {@code Expect: 100-continue} waits for {@code 100 Continue}
     * before it sends the body anyway. Default value
     * ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_EXPECT_CONTINUE_TIMEOUT_SECONDS} second).
     * {@code null} waits until the read timeout.
     *
     * @param expectContinueTimeout The time to wait for {@code 100 Continue}
     * @since 5.3.0
     */
    public void setExpectContinueTimeout(@Nullable Duration expectContinueTimeout) {
        this.expectContinueTimeout = expectContinueTimeout;
    }

    /**
     * How long a WebSocket connect waits for the response to its upgrade request once connected:
     * a server that does not answer in time fails the connect with a
     * {@link io.micronaut.http.client.exceptions.ReadTimeoutException}, and the connection is
     * closed. Empty, the default, to wait without a limit.
     * [available in the Netty HTTP client]
     *
     * @return The WebSocket handshake timeout
     * @since 5.3.0
     */
    @Experimental
    public Optional<Duration> getHandshakeTimeout() {
        return Optional.ofNullable(handshakeTimeout);
    }

    /**
     * Sets how long a WebSocket connect waits for the response to its upgrade request once
     * connected. {@code null}, the default, waits without a limit.
     *
     * @param handshakeTimeout The WebSocket handshake timeout
     * @since 5.3.0
     */
    @Experimental
    public void setHandshakeTimeout(@Nullable Duration handshakeTimeout) {
        this.handshakeTimeout = handshakeTimeout;
    }

    /**
     * For WebSockets, the {@link #getReadTimeout()} method does not apply instead a configurable
     * idle timeout is applied.
     *
     * @param readIdleTimeout The read idle time
     */
    public void setReadIdleTimeout(@Nullable Duration readIdleTimeout) {
        this.readIdleTimeout = readIdleTimeout;
    }

    /**
     * Sets the idle timeout for connections in the client connection pool. A connection is closed
     * once it has had no running request for this time, counted from the end of the last request.
     * Defaults to 60 seconds. {@code null}, zero or a negative value disables the timeout.
     *
     * @param connectionPoolIdleTimeout The connection pool idle timeout
     */
    public void setConnectionPoolIdleTimeout(@Nullable Duration connectionPoolIdleTimeout) {
        this.connectionPoolIdleTimeout = connectionPoolIdleTimeout;
    }

    /**
     * Sets the connect timeout.
     *
     * @param connectTimeout The connect timeout
     */
    public void setConnectTimeout(@Nullable Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    /**
     * Sets the connect timeout.
     *
     * @param connectTtl The connect timeout
     */
    public void setConnectTtl(@Nullable Duration connectTtl) {
        this.connectTtl = connectTtl;
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The number of threads the client should use for requests
     */
    public OptionalInt getNumOfThreads() {
        return numOfThreads != null ? OptionalInt.of(numOfThreads) : OptionalInt.empty();
    }

    /**
     * Sets the number of threads the client should use for requests.
     *
     * @param numOfThreads The number of threads the client should use for requests
     */
    public void setNumOfThreads(@Nullable Integer numOfThreads) {
        this.numOfThreads = numOfThreads;
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return An {@link Optional} {@code ThreadFactory}
     */
    public Optional<Class<? extends ThreadFactory>> getThreadFactory() {
        return Optional.ofNullable(threadFactory);
    }

    /**
     * Sets a thread factory.
     *
     * @param threadFactory The thread factory
     */
    public void setThreadFactory(@Nullable Class<? extends ThreadFactory> threadFactory) {
        this.threadFactory = threadFactory;
    }

    /**
     * The maximum number of exchanges in flight across all clients using this configuration,
     * including requests to different hosts and over many connections and HTTP/2 streams. An
     * exchange is counted from the selection of an instance until its response body is done,
     * also through the redirects it follows, and requests with an absolute URI count too. An
     * exchange over the limit fails immediately with a {@link ConcurrencyLimitExceededException}.
     * Each {@link ServiceHttpClientConfiguration service} inherits the limit of the default
     * configuration with permits of its own, and can override it; {@code 0} disables it.
     *
     * @return The maximum number of exchanges in flight, or {@code 0} (the default) for no limit
     * @since 5.3.4
     */
    @Experimental
    public int getMaxConcurrentRequests() {
        return maxConcurrentRequests;
    }

    /**
     * Sets the maximum number of requests in flight at once for the clients using this
     * configuration (experimental). A request over the limit fails immediately with a
     * ConcurrencyLimitExceededException, without waiting. 0 disables the limit. Services inherit
     * micronaut.http.client.max-concurrent-requests and count their requests separately. Once a
     * client uses the configuration, a change is ignored with a warning until a restart.
     * Default value (0).
     *
     * <p>A different limit set after a client was created with this configuration, or after
     * {@link #getConcurrencyLimiter()} was called, does not apply: the clients hold the limiter.
     * It is logged and ignored rather than thrown, so that a configuration refresh that changes
     * the limit still refreshes the other configuration beans. In particular, a limit set on a
     * configuration whose clients were created without one is ignored: those clients stay
     * unlimited, and the change is logged as an error.</p>
     *
     * @param maxConcurrentRequests The maximum number of exchanges in flight, or {@code 0} for no limit
     * @throws IllegalArgumentException If the limit is negative
     * @since 5.3.4
     */
    @Experimental
    public void setMaxConcurrentRequests(int maxConcurrentRequests) {
        if (maxConcurrentRequests < 0) {
            throw new IllegalArgumentException("max-concurrent-requests must not be negative: " + maxConcurrentRequests);
        }
        synchronized (concurrencyLimitLock) {
            if (concurrencyLimitUsed && maxConcurrentRequests != this.maxConcurrentRequests) {
                // clients hold the limiter: a different limit would not apply to all of them. A
                // refresh binds through this setter too, and an exception would stop it from
                // refreshing the configuration beans after this one
                if (this.maxConcurrentRequests == 0) {
                    // a limit meant to protect stays off: louder than another change
                    LOG.error("The limit of {} for max-concurrent-requests of [{}] is ignored and its clients stay unlimited: "
                        + "they were created before the limit was set. Restart the application to apply it, or set the limit before creating clients.",
                        maxConcurrentRequests, concurrencyLimiterName());
                } else {
                    LOG.warn("The change of max-concurrent-requests of [{}] from {} to {} is ignored: clients already use the limit. "
                        + "Restart the application to apply it, or set the limit before creating clients.",
                        concurrencyLimiterName(), this.maxConcurrentRequests, maxConcurrentRequests);
                }
                return;
            }
            this.maxConcurrentRequests = maxConcurrentRequests;
        }
    }

    /**
     * Returns the limiter that counts the requests in flight of this configuration, or
     * {@code null} if there is no limit. Calling it fixes the limit, even when it is {@code 0}:
     * {@link #setMaxConcurrentRequests(int)} ignores a change after that. The clients created with
     * this configuration share the limiter. A {@link ServiceHttpClientConfiguration service}
     * inherits the limit of the default configuration with a limiter of its own.
     *
     * <p>The limiter of a service configuration is named after the service id. Every other
     * configuration names its limiter {@code default}, so limiters of different non-service
     * configurations cannot be told apart by name.</p>
     *
     * @return The limiter, or {@code null} if there is no limit
     * @since 5.3.4
     */
    @Experimental
    public @Nullable ClientConcurrencyLimiter getConcurrencyLimiter() {
        synchronized (concurrencyLimitLock) {
            concurrencyLimitUsed = true;
            if (concurrencyLimiter == null && maxConcurrentRequests > 0) {
                concurrencyLimiter = new ClientConcurrencyLimiter(concurrencyLimiterName(), maxConcurrentRequests);
            }
            return concurrencyLimiter;
        }
    }

    /**
     * Service configurations override this to identify their limiter in metrics and exceptions.
     *
     * @return The name of this configuration's limiter
     */
    String concurrencyLimiterName() {
        return "default";
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The maximum content length the client can consume
     */
    public int getMaxContentLength() {
        return maxContentLength;
    }

    /**
     * Sets the maximum content length the client can consume. Default value ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_MAX_CONTENT_LENGTH} =&gt; 10MB).
     *
     * @param maxContentLength The maximum content length the client can consume
     */
    public void setMaxContentLength(@ReadableBytes int maxContentLength) {
        this.maxContentLength = maxContentLength;
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The maximum header size the client can handle
     */
    public int getMaxHeaderSize() {
        return maxHeaderSize;
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The maximum initial line length the client can handle
     * @since 5.0.0
     */
    public int getMaxInitialLineLength() {
        return maxInitialLineLength;
    }

    /**
     * [available in the Netty HTTP client].
     *
     * @return The maximum chunk size the client can handle
     * @since 5.0.0
     */
    public int getMaxChunkSize() {
        return maxChunkSize;
    }

    /**
     * Sets the maximum header size the client can handle. Default value ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_MAX_HEADER_SIZE}).
     *
     * @param maxHeaderSize The maximum header size the client can handle
     */
    public void setMaxHeaderSize(@ReadableBytes int maxHeaderSize) {
        this.maxHeaderSize = maxHeaderSize;
    }

    /**
     * Sets the maximum initial line length the client can handle. Default value ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_MAX_INITIAL_LINE_LENGTH}).
     *
     * @param maxInitialLineLength The maximum initial line length the client can handle
     * @since 5.0.0
     */
    public void setMaxInitialLineLength(@ReadableBytes int maxInitialLineLength) {
        this.maxInitialLineLength = maxInitialLineLength;
    }

    /**
     * Sets the maximum chunk size the client can handle. Default value ({@value io.micronaut.http.client.HttpClientConfiguration#DEFAULT_MAX_CHUNK_SIZE}).
     *
     * @param maxChunkSize The maximum chunk size the client can handle
     * @since 5.0.0
     */
    public void setMaxChunkSize(@ReadableBytes int maxChunkSize) {
        this.maxChunkSize = maxChunkSize;
    }

    /**
     * <p>The proxy to use. For authentication specify http.proxyUser and http.proxyPassword system properties.</p>
     *
     * <p>Alternatively configure a {@code java.net.ProxySelector}</p>
     *
     * @return The proxy type
     */
    public Proxy.Type getProxyType() {
        return proxyType;
    }

    /**
     * @param proxyType The proxy type
     */
    public void setProxyType(Proxy.Type proxyType) {
        this.proxyType = proxyType;
    }

    /**
     * The proxy to use. For authentication specify http.proxyUser and http.proxyPassword system properties.
     * <p>
     * Alternatively configure a {@code java.net.ProxySelector}
     *
     * @return The optional proxy address
     */
    public Optional<SocketAddress> getProxyAddress() {
        return Optional.ofNullable(proxyAddress);
    }

    /**
     * Sets a proxy address.
     *
     * @param proxyAddress The proxy address
     */
    public void setProxyAddress(@Nullable SocketAddress proxyAddress) {
        this.proxyAddress = proxyAddress;
    }

    /**
     * @return The proxy username to use
     */
    public Optional<String> getProxyUsername() {
        String type = proxyType.name().toLowerCase(Locale.ROOT);
        return proxyUsername != null ? Optional.of(proxyUsername) : Optional.ofNullable(CachedEnvironment.getProperty(type + ".proxyUser"));
    }

    /**
     * Sets the proxy username to use.
     *
     * @param proxyUsername The proxy username to use
     */
    public void setProxyUsername(String proxyUsername) {
        this.proxyUsername = proxyUsername;
    }

    /**
     * @return The proxy password to use.
     */
    @SuppressWarnings("WeakerAccess")
    public Optional<String> getProxyPassword() {
        String type = proxyType.name().toLowerCase(Locale.ROOT);
        return proxyPassword != null ? Optional.of(proxyPassword) : Optional.ofNullable(CachedEnvironment.getProperty(type + ".proxyPassword"));
    }

    /**
     * Sets the proxy password.
     *
     * @param proxyPassword The proxy password
     */
    public void setProxyPassword(String proxyPassword) {
        this.proxyPassword = proxyPassword;
    }

    /**
     * The TLS configuration of the connection to an HTTP proxy. When set and
     * {@link SslConfiguration#isEnabled() enabled}, the client connects to the HTTP proxy over TLS
     * (an HTTPS proxy) and sends the {@code CONNECT} request for the target inside that
     * connection. A request to an {@code https} target is then encrypted twice: once to the proxy,
     * and once end to end inside the tunnel. The settings of this configuration only apply to the
     * connection to the proxy, the connection to the target keeps using
     * {@link #getSslConfiguration()}. It applies to the proxies of the {@link Proxy.Type#HTTP} type,
     * including those a {@link #getProxySelector() proxy selector} returns. A SOCKS proxy is
     * always connected to in plaintext.
     *
     * [available in the Netty HTTP client].
     *
     * @return The TLS configuration of the connection to the proxy, if any
     * @since 5.3.0
     */
    public Optional<SslConfiguration> getProxySslConfiguration() {
        return Optional.ofNullable(proxySslConfiguration);
    }

    /**
     * Sets the TLS configuration of the connection to an HTTP proxy. See
     * {@link #getProxySslConfiguration()}.
     *
     * @param proxySslConfiguration The TLS configuration of the connection to the proxy, or
     *                              {@code null} to connect to the proxy in plaintext
     * @since 5.3.0
     */
    public void setProxySslConfiguration(@Nullable SslConfiguration proxySslConfiguration) {
        this.proxySslConfiguration = proxySslConfiguration;
    }

    /**
     * How the client sends requests through an HTTP proxy, see {@link HttpProxyMode}. Default:
     * {@link HttpProxyMode#TUNNEL}. [available in the Netty HTTP client].
     *
     * @return The proxy mode
     * @since 5.3.4
     */
    public HttpProxyMode getProxyMode() {
        return proxyMode;
    }

    /**
     * Sets how the client sends requests through an HTTP proxy. See {@link #getProxyMode()}.
     *
     * @param proxyMode The proxy mode
     * @since 5.3.4
     */
    public void setProxyMode(HttpProxyMode proxyMode) {
        this.proxyMode = Objects.requireNonNull(proxyMode, "proxyMode");
    }

    /**
     * Sets the proxy selector.
     * ProxySelector decides what proxy to use and take precedence over {@link #setProxyAddress(SocketAddress)} and {@link #setProxyType(Proxy.Type)}.
     *
     * @param proxySelector The proxy selector to use
     */
    public void setProxySelector(@Nullable ProxySelector proxySelector) {
        this.proxySelector = proxySelector;
    }

    /**
     * @return The proxy selector provided
     */
    public Optional<ProxySelector> getProxySelector() {
        return Optional.ofNullable(proxySelector);
    }

    /**
     * Resolves a proxy to use for connection.
     * <p>
     * If ProxySelector is set by {@link #setProxySelector(ProxySelector)} then it constructs URI and pass it to {@link ProxySelector#select(URI)}.
     * First proxy returned by proxy selector will be used. If no proxy is returned by select, then {@link Proxy#NO_PROXY} will be used.
     * <p>
     * If ProxySelector is not set then parameters are ignored and a proxy as defined by {@link #setProxyAddress(SocketAddress)} and {@link #setProxyType(Proxy.Type)} will be returned.
     * If no proxy is defined then parameters are ignored and {@link Proxy#NO_PROXY} is returned.
     *
     * @param isSsl is it http or https connection
     * @param host  connection host
     * @param port  connection port
     * @return A non null proxy instance
     */
    public Proxy resolveProxy(boolean isSsl, String host, int port) {
        try {
            if (proxySelector != null) {
                final URI uri = new URI(isSsl ? "https" : "http", null, host, port, null, null, null);
                return getProxySelector()
                        .flatMap(selector -> selector.select(uri).stream().findFirst())
                        .orElse(Proxy.NO_PROXY);
            } else if (proxyAddress != null) {
                return new Proxy(getProxyType(), proxyAddress);
            }
            return Proxy.NO_PROXY;
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * The connection mode to use for <i>plaintext</i> (http as opposed to https) connections.
     * <br>
     * <b>Note: If {@link #httpVersion} is set, this setting is ignored!</b>
     *
     * [available in the Netty HTTP client].
     *
     * @return The plaintext connection mode.
     * @since 4.0.0
     */
    public HttpVersionSelection.PlaintextMode getPlaintextMode() {
        return plaintextMode;
    }

    /**
     * The connection mode to use for <i>plaintext</i> (http as opposed to https) connections.
     * <br>
     * <b>Note: If {@link #httpVersion} is set, this setting is ignored!</b>
     *
     * @param plaintextMode The plaintext connection mode.
     * @since 4.0.0
     */
    public void setPlaintextMode(HttpVersionSelection.PlaintextMode plaintextMode) {
        this.plaintextMode = Objects.requireNonNull(plaintextMode, "plaintextMode");
    }

    /**
     * The protocols to support for TLS ALPN. If HTTP 2 is included, this will also restrict the
     * TLS cipher suites to those supported by the HTTP 2 standard.
     * <br>
     * <b>Note: If {@link #httpVersion} is set, this setting is ignored!</b>
     * [available in the Netty HTTP client].
     *
     * @return The supported ALPN protocols.
     * @since 4.0.0
     */
    public List<String> getAlpnModes() {
        return alpnModes;
    }

    /**
     * The protocols to support for TLS ALPN. If HTTP 2 is included, this will also restrict the
     * TLS cipher suites to those supported by the HTTP 2 standard.
     * <br>
     * <b>Note: If {@link #httpVersion} is set, this setting is ignored!</b>
     *
     * @param alpnModes The supported ALPN protocols.
     * @since 4.0.0
     */
    public void setAlpnModes(List<String> alpnModes) {
        this.alpnModes = Objects.requireNonNull(alpnModes, "alpnModes");
    }

    /**
     * Whether to allow blocking a netty event loop with a call to {@link BlockingHttpClient}. When
     * this is off (the default), any calls that block an event loop will throw an error. Such
     * calls are almost always a mistake that can lead to hard-to-debug transient issues such as
     * read timeouts. Only enable this setting if you are sure you won't hit such a bug.
     *
     * @return {@code true} if blocking an event loop should be allowed
     */
    public boolean isAllowBlockEventLoop() {
        return allowBlockEventLoop;
    }

    /**
     * Whether to allow blocking a netty event loop with a call to {@link BlockingHttpClient}. When
     * this is off (the default), any calls that block an event loop will throw an error. Such
     * calls are almost always a mistake that can lead to hard-to-debug transient issues such as
     * read timeouts. Only enable this setting if you are sure you won't hit such a bug.
     * <br>
     * Default value: {@value DEFAULT_ALLOW_BLOCK_EVENT_LOOP}
     *
     * @param allowBlockEventLoop {@code true} if blocking an event loop should be allowed
     */
    public void setAllowBlockEventLoop(boolean allowBlockEventLoop) {
        this.allowBlockEventLoop = allowBlockEventLoop;
    }

    /**
     * Whether exceptions thrown from a {@link BlockingHttpClient} call (including declarative
     * clients with a synchronous return type) should have their stack trace replaced with the
     * stack trace of the calling thread. Such exceptions are usually constructed on an event
     * loop, so by default their stack trace does not mention the code that made the call. When
     * enabled, the original stack trace is kept as a suppressed exception.
     *
     * @return {@code true} if the stack trace of the caller should be used
     * @since 5.3.0
     */
    public boolean isBlockingCallerStackTrace() {
        return blockingCallerStackTrace;
    }

    /**
     * Whether exceptions thrown from a {@link BlockingHttpClient} call (including declarative
     * clients with a synchronous return type) should have their stack trace replaced with the
     * stack trace of the calling thread. Such exceptions are usually constructed on an event
     * loop, so by default their stack trace does not mention the code that made the call. When
     * enabled, the original stack trace is kept as a suppressed exception.
     * <br>
     * Default value: {@value DEFAULT_BLOCKING_CALLER_STACK_TRACE}
     *
     * @param blockingCallerStackTrace {@code true} if the stack trace of the caller should be used
     * @since 5.3.0
     */
    public void setBlockingCallerStackTrace(boolean blockingCallerStackTrace) {
        this.blockingCallerStackTrace = blockingCallerStackTrace;
    }

    /**
     * @return The address policy for new connections, or {@code null} for unrestricted access
     * @since 5.3.4
     */
    @Experimental
    public @Nullable HttpClientAddressPolicy getAddressPolicy() {
        return addressPolicy;
    }

    /**
     * Set in code only. The client reads it once when it is created; later changes do not affect it.
     * @param addressPolicy The policy to apply before connecting, or {@code null} to disable it
     * @since 5.3.4
     */
    @Experimental
    public void setAddressPolicy(@Nullable HttpClientAddressPolicy addressPolicy) {
        this.addressPolicy = addressPolicy;
    }

    /**
     * Configure how DNS records are resolved. Ignored if {@link #getAddressResolverGroupName()} is
     * non-null. This option is specific to the netty client.
     *
     * @return The DNS resolution mode
     * @since 4.6.0
     */
    public DnsResolutionMode getDnsResolutionMode() {
        return dnsResolutionMode;
    }

    /**
     * Configure how DNS records are resolved. Ignored if {@link #getAddressResolverGroupName()} is
     * non-null. This option is specific to the netty client.
     *
     * @param dnsResolutionMode The DNS resolution mode
     * @since 4.6.0
     */
    public void setDnsResolutionMode(DnsResolutionMode dnsResolutionMode) {
        this.dnsResolutionMode = dnsResolutionMode;
    }

    /**
     * Name of a fixed netty AddressResolverGroup to use for this client, or {@code null} to
     * instead use {@link #getDnsResolutionMode()}. This option is specific to the netty client.
     *
     * @return The bean name of the resolver group
     * @since 4.6.0
     */
    public @Nullable String getAddressResolverGroupName() {
        return addressResolverGroupName;
    }

    /**
     * Name of a fixed netty AddressResolverGroup to use for this client, or {@code null} to
     * instead use {@link #getDnsResolutionMode()}. This option is specific to the netty client.
     *
     * @param addressResolverGroupName The bean name of the resolver group
     * @since 4.6.0
     */
    public void setAddressResolverGroupName(@Nullable String addressResolverGroupName) {
        this.addressResolverGroupName = addressResolverGroupName;
    }

    /**
     * Obtains the HTTP/2 configuration.
     *
     * @return The HTTP/2 configuration.
     * @since 4.6.0
     */
    public HttpClientConfiguration.@Nullable Http2ClientConfiguration getHttp2Configuration() {
        return null;
    }

    /**
     * The path pattern to use for logging outgoing connections to pcap. This is an unsupported option: Behavior may
     * change, or it may disappear entirely, without notice! Only implemented for netty.
     *
     * @return The path pattern, or {@code null} if logging is disabled.
     */
    @Internal
    @Nullable
    public String getPcapLoggingPathPattern() {
        return pcapLoggingPathPattern;
    }

    /**
     * The path pattern to use for logging outgoing connections to pcap. This is an unsupported option: Behavior may
     * change, or it may disappear entirely, without notice! Only implemented for netty.
     *
     * @param pcapLoggingPathPattern The path pattern, or {@code null} to disable logging.
     */
    @Internal
    public void setPcapLoggingPathPattern(@Nullable String pcapLoggingPathPattern) {
        this.pcapLoggingPathPattern = pcapLoggingPathPattern;
    }

    /**
     * Configuration for the HTTP client connnection pool.
     */
    public static class ConnectionPoolConfiguration implements Toggleable {
        /**
         * The prefix to use for configuration.
         */
        public static final String PREFIX = "pool";

        /**
         * The default enable value.
         */
        @SuppressWarnings("WeakerAccess")
        public static final boolean DEFAULT_ENABLED = true;

        private int maxPendingConnections = 4;

        private int maxConcurrentRequestsPerHttp2Connection = Integer.MAX_VALUE;
        private int maxConcurrentHttp1Connections = 1000;
        private int maxConcurrentHttp2Connections = 1;

        private int maxPendingAcquires = Integer.MAX_VALUE;

        @Nullable
        private Duration acquireTimeout;

        private boolean enabled = DEFAULT_ENABLED;

        private HttpClientConfiguration.ConnectionPoolConfiguration.ConnectionLocality connectionLocality = ConnectionLocality.PREFERRED;

        private PoolVersion version = PoolVersion.V4_9;

        /**
         * Default constructor.
         */
        public ConnectionPoolConfiguration() {
        }

        /**
         * Copy constructor.
         *
         * @param copy The connection pool configuration to copy
         */
        protected ConnectionPoolConfiguration(@Nullable ConnectionPoolConfiguration copy) {
            if (copy != null) {
                this.maxPendingConnections = copy.getMaxPendingConnections();
                this.maxConcurrentRequestsPerHttp2Connection = copy.getMaxConcurrentRequestsPerHttp2Connection();
                this.maxConcurrentHttp1Connections = copy.getMaxConcurrentHttp1Connections();
                this.maxConcurrentHttp2Connections = copy.getMaxConcurrentHttp2Connections();
                this.maxPendingAcquires = copy.getMaxPendingAcquires();
                this.acquireTimeout = copy.getAcquireTimeout().orElse(null);
                this.enabled = copy.isEnabled();
                // code without null checks can still set these to null
                //noinspection DataFlowIssue
                this.connectionLocality = Objects.requireNonNullElse(copy.getConnectionLocality(), this.connectionLocality);
                //noinspection DataFlowIssue
                this.version = Objects.requireNonNullElse(copy.getVersion(), this.version);
            }
        }

        /**
         * Whether connection pooling is enabled.
         * [available in the Netty HTTP client]
         * @return True if connection pooling is enabled
         */
        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether connection pooling is enabled. Default value ({@value io.micronaut.http.client.HttpClientConfiguration.ConnectionPoolConfiguration#DEFAULT_ENABLED}).
         *
         * @param enabled True if it is enabled
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * Maximum number of futures awaiting connection acquisition. Defaults to no maximum.
         * [available in the Netty HTTP client]
         * @return The max pending requires
         */
        public int getMaxPendingAcquires() {
            return maxPendingAcquires;
        }

        /**
         * Sets the max pending acquires.
         *
         * @param maxPendingAcquires The max pending acquires
         */
        public void setMaxPendingAcquires(int maxPendingAcquires) {
            this.maxPendingAcquires = maxPendingAcquires;
        }

        /**
         * The time to wait to acquire a connection.
         * [available in the Netty HTTP client]
         * @return The timeout as a duration.
         */
        public Optional<Duration> getAcquireTimeout() {
            return Optional.ofNullable(acquireTimeout);
        }

        /**
         * Sets the timeout to wait for a connection.
         *
         * @param acquireTimeout The acquire timeout
         */
        public void setAcquireTimeout(@Nullable Duration acquireTimeout) {
            this.acquireTimeout = acquireTimeout;
        }

        /**
         * The maximum number of <i>pending</i> (new) connections before they are assigned to a
         * pool.
         * [available in the Netty HTTP client]
         * @return The maximum number of pending connections
         * @since 4.0.0
         */
        public int getMaxPendingConnections() {
            return maxPendingConnections;
        }

        /**
         * The maximum number of <i>pending</i> (new) connections before they are assigned to a
         * pool.
         *
         * @param maxPendingConnections The maximum number of pending connections
         * @since 4.0.0
         */
        public void setMaxPendingConnections(int maxPendingConnections) {
            this.maxPendingConnections = maxPendingConnections;
        }

        /**
         * The maximum number of requests (streams) that can run concurrently on one HTTP2
         * connection.
         * [available in the Netty HTTP client]
         * @return The maximum concurrent request count
         * @since 4.0.0
         */
        public int getMaxConcurrentRequestsPerHttp2Connection() {
            return maxConcurrentRequestsPerHttp2Connection;
        }

        /**
         * The maximum number of requests (streams) that can run concurrently on one HTTP2
         * connection.
         *
         * @param maxConcurrentRequestsPerHttp2Connection The maximum concurrent request count
         * @since 4.0.0
         */
        public void setMaxConcurrentRequestsPerHttp2Connection(int maxConcurrentRequestsPerHttp2Connection) {
            this.maxConcurrentRequestsPerHttp2Connection = maxConcurrentRequestsPerHttp2Connection;
        }

        /**
         * The maximum number of concurrent HTTP1 connections in the pool.
         * [available in the Netty HTTP client]
         * @return The maximum concurrent connection count
         * @since 4.0.0
         */
        public int getMaxConcurrentHttp1Connections() {
            return maxConcurrentHttp1Connections;
        }

        /**
         * The maximum number of concurrent HTTP1 connections in the pool.
         *
         * @param maxConcurrentHttp1Connections The maximum concurrent connection count
         * @since 4.0.0
         */
        public void setMaxConcurrentHttp1Connections(int maxConcurrentHttp1Connections) {
            this.maxConcurrentHttp1Connections = maxConcurrentHttp1Connections;
        }

        /**
         * The maximum number of concurrent HTTP2 connections in the pool.
         * [available in the Netty HTTP client]
         * @return The maximum concurrent connection count
         * @since 4.0.0
         */
        public int getMaxConcurrentHttp2Connections() {
            return maxConcurrentHttp2Connections;
        }

        /**
         * The maximum number of concurrent HTTP2 connections in the pool.
         *
         * @param maxConcurrentHttp2Connections The maximum concurrent connection count
         * @since 4.0.0
         */
        public void setMaxConcurrentHttp2Connections(int maxConcurrentHttp2Connections) {
            this.maxConcurrentHttp2Connections = maxConcurrentHttp2Connections;
        }

        /**
         * Optimize locality of client connections depending on which event loop makes a request.
         * [available in the Netty HTTP client]
         *
         * @return The locality configuration
         * @since 4.8.0
         */
        public HttpClientConfiguration.ConnectionPoolConfiguration.ConnectionLocality getConnectionLocality() {
            return connectionLocality;
        }

        /**
         * Optimize locality of client connections depending on which event loop makes a request.
         * [available in the Netty HTTP client]
         *
         * @param connectionLocality The locality configuration
         * @since 4.8.0
         */
        public void setConnectionLocality(HttpClientConfiguration.ConnectionPoolConfiguration.ConnectionLocality connectionLocality) {
            this.connectionLocality = connectionLocality;
        }

        /**
         * The version of the connection pool implementation. Defaults to {@code V4_9}, can be set
         * to the deprecated {@code V4_0} for compatibility.
         *
         * @return The pool version
         */
        public PoolVersion getVersion() {
            return version;
        }

        /**
         * The version of the connection pool implementation. Defaults to {@code V4_9}, can be set
         * to the deprecated {@code V4_0} for compatibility.
         *
         * @param version The pool version
         */
        public void setVersion(PoolVersion version) {
            this.version = version;
        }

        /**
         * Options for {@link #connectionLocality}.
         *
         * @since 4.8.0
         */
        public enum ConnectionLocality {
            /**
             * Do not consider locality when selecting a connection.
             */
            IGNORE,
            /**
             * If a request is made from an event loop, and a connection is already in the pool
             * from that same event loop, prefer using that connection. When a new connection needs
             * to be created, also prefer the current event loop.
             */
            PREFERRED,
            /**
             * If a request is made from an event loop, and a connection is already in the pool
             * from that same event loop, use that connection. Otherwise, force creating a new
             * connection on the same event loop. Please ensure that settings such as
             * {@link #maxPendingConnections} are also high enough to create new connections.
             */
            ENFORCED_IF_SAME_GROUP,
            /**
             * Same as {@link #ENFORCED_IF_SAME_GROUP}, but if a request is made from outside the
             * event loop group of the client, fail <i>a</i> request. Note that there is no
             * guarantee that the offending request is the only request seeing a failure, so the
             * exception should only be used as a warning that you are using the client in a way
             * that you did not intend.
             */
            ENFORCED_ALWAYS,
        }

        /**
         * Different pool implementation versions, for compatibility.
         *
         * @since 4.9.0
         */
        public enum PoolVersion {
            /**
             * The connection pool introduced in micronaut-core 4.0.0.
             *
             * @deprecated Kept for compatibility only, will be removed in a future release. Use
             * the default {@link #V4_9} instead. Selecting this version logs a warning.
             */
            @Deprecated(since = "5.3.0")
            V4_0,
            /**
             * The connection pool introduced in micronaut-core 4.9.0.
             */
            V4_9
        }
    }

    /**
     * Configuration for WebSocket client compression extensions.
     */
    public static class WebSocketCompressionConfiguration implements Toggleable {

        /**
         * The prefix to use for configuration.
         */
        public static final String PREFIX = "ws.compression";

        /**
         * The default enable value.
         */
        @SuppressWarnings("WeakerAccess")
        public static final boolean DEFAULT_ENABLED = true;

        private boolean enabled = DEFAULT_ENABLED;

        /**
         * Whether deflate compression is enabled for client WebSocket connections.
         *
         * @return True if the per message deflate extension is enabled.
         */
        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether the per message deflate extension is enabled for WebSocket connections.
         * Default value ({@link io.micronaut.http.client.HttpClientConfiguration.WebSocketCompressionConfiguration#DEFAULT_ENABLED}).
         *
         * @param enabled True is it is enabled.
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /**
     * HTTP/2-specific client configuration.
     *
     * @since 4.6.0
     */
    public static class Http2ClientConfiguration {
        /**
         * The prefix to use for configuration.
         */
        public static final String PREFIX = "http2";

        /**
         * The default max header list size in bytes.
         */
        @SuppressWarnings("WeakerAccess")
        public static final int DEFAULT_MAX_HEADER_LIST_SIZE = 8192;

        /**
         * The default initial flow-control window size of a stream, in bytes.
         *
         * @since 5.3.0
         */
        @SuppressWarnings("WeakerAccess")
        public static final int DEFAULT_INITIAL_WINDOW_SIZE = 1024 * 1024;

        /**
         * The flow-control window size every HTTP/2 endpoint starts with, as fixed by the
         * protocol. Kept as a literal because this module does not depend on netty, where it is
         * {@code Http2CodecUtil.DEFAULT_WINDOW_SIZE}.
         */
        private static final int PROTOCOL_DEFAULT_WINDOW_SIZE = 65535;

        @Nullable
        private Duration pingIntervalRead = null;

        @Nullable
        private Duration pingIntervalWrite = null;

        @Nullable
        private Duration pingIntervalIdle = null;

        private int maxHeaderListSize = DEFAULT_MAX_HEADER_LIST_SIZE;

        @Nullable
        private Integer initialWindowSize = DEFAULT_INITIAL_WINDOW_SIZE;

        @Nullable
        private Integer initialConnectionWindowSize;

        /**
         * Default constructor.
         */
        public Http2ClientConfiguration() {
        }

        /**
         * Copy constructor.
         *
         * @param copy The HTTP/2 configuration to copy
         */
        protected Http2ClientConfiguration(@Nullable Http2ClientConfiguration copy) {
            if (copy != null) {
                this.pingIntervalRead = copy.getPingIntervalRead();
                this.pingIntervalWrite = copy.getPingIntervalWrite();
                this.pingIntervalIdle = copy.getPingIntervalIdle();
                this.maxHeaderListSize = copy.getMaxHeaderListSize();
                this.initialWindowSize = copy.getInitialWindowSize();
                this.initialConnectionWindowSize = copy.getInitialConnectionWindowSize();
            }
        }

        /**
         * For HTTP/2 connections, the interval from the last inbound message to when an automated ping
         * should be sent. This can be used to keep low-traffic connections alive.
         *
         * @return The timeout when to send a ping frame
         */
        @Nullable
        public Duration getPingIntervalRead() {
            return pingIntervalRead;
        }

        /**
         * For HTTP/2 connections, the interval from the last inbound message to when an automated ping
         * should be sent. This can be used to keep low-traffic connections alive.
         *
         * @param pingIntervalRead The timeout when to send a ping frame
         */
        public void setPingIntervalRead(@Nullable Duration pingIntervalRead) {
            this.pingIntervalRead = pingIntervalRead;
        }

        /**
         * For HTTP/2 connections, the interval from the last outbound message to when an automated ping
         * should be sent. This can be used to keep low-traffic connections alive.
         *
         * @return The timeout when to send a ping frame
         */
        @Nullable
        public Duration getPingIntervalWrite() {
            return pingIntervalWrite;
        }

        /**
         * For HTTP/2 connections, the interval from the last outbound message to when an automated ping
         * should be sent. This can be used to keep low-traffic connections alive.
         *
         * @param pingIntervalWrite The timeout when to send a ping frame
         */
        public void setPingIntervalWrite(@Nullable Duration pingIntervalWrite) {
            this.pingIntervalWrite = pingIntervalWrite;
        }

        /**
         * For HTTP/2 connections, the interval from the last message (inbound or outbound) to when an
         * automated ping should be sent. This can be used to keep low-traffic connections alive.
         *
         * @return The timeout when to send a ping frame
         */
        @Nullable
        public Duration getPingIntervalIdle() {
            return pingIntervalIdle;
        }

        /**
         * For HTTP/2 connections, the interval from the last message (inbound or outbound) to when an
         * automated ping should be sent. This can be used to keep low-traffic connections alive.
         *
         * @param pingIntervalIdle The timeout when to send a ping frame
         */
        public void setPingIntervalIdle(@Nullable Duration pingIntervalIdle) {
            this.pingIntervalIdle = pingIntervalIdle;
        }

        /**
         * [available in the Netty HTTP client].
         *
         * @return The maximum allowed compressed header list size (in bytes) after decompression
         * using HPACK (the HTTP/2 header compression algorithm).
         */
        public int getMaxHeaderListSize() {
            return maxHeaderListSize;
        }

        /**
         * Sets the maximum header list size the client can handle. Default value ({@value io.micronaut.http.client.HttpClientConfiguration.Http2ClientConfiguration#DEFAULT_MAX_HEADER_LIST_SIZE}).
         *
         * @param maxHeaderListSize The maximum header list size the client can handle
         */
        public void setMaxHeaderListSize(@ReadableBytes int maxHeaderListSize) {
            this.maxHeaderListSize = maxHeaderListSize;
        }

        /**
         * [available in the Netty HTTP client].
         *
         * @return The {@code SETTINGS_INITIAL_WINDOW_SIZE} the client advertises, or {@code null}
         * to leave it unset and keep netty's default.
         * @see #setInitialWindowSize(Integer)
         * @since 5.3.0
         */
        @Nullable
        public Integer getInitialWindowSize() {
            return initialWindowSize;
        }

        /**
         * Sets the {@code SETTINGS_INITIAL_WINDOW_SIZE} the client advertises, i.e. how many
         * response body bytes a server may send on one stream before the client has to
         * acknowledge them with a {@code WINDOW_UPDATE}. Default value
         * ({@value io.micronaut.http.client.HttpClientConfiguration.Http2ClientConfiguration#DEFAULT_INITIAL_WINDOW_SIZE}),
         * {@code null} to leave the setting unset and keep netty's default.
         * <p>
         * The receive window of the connection as a whole follows: it is raised by twice the
         * amount by which this value exceeds the protocol default of 65535 bytes, so that a single
         * stream cannot use up the whole connection window, and
         * {@link #setInitialConnectionWindowSize(Integer)} raises it further. Both windows are
         * only refilled as the response body is consumed, so a client that holds on to unread
         * response data can buffer that much per connection. The protocol default is restored by
         * setting this to 65535.
         *
         * @param initialWindowSize The initial flow-control window size of a stream, in bytes
         * @throws IllegalArgumentException if the value is negative
         * @since 5.3.0
         */
        public void setInitialWindowSize(@ReadableBytes @Nullable Integer initialWindowSize) {
            if (initialWindowSize != null && initialWindowSize < 0) {
                throw new IllegalArgumentException("initial-window-size must not be negative but was " + initialWindowSize);
            }
            this.initialWindowSize = initialWindowSize;
        }

        /**
         * [available in the Netty HTTP client].
         *
         * @return The initial flow-control window size of the connection as a whole, or
         * {@code null} to derive it from {@link #setInitialWindowSize(Integer)}.
         * @see #setInitialConnectionWindowSize(Integer)
         * @since 5.3.0
         */
        @Nullable
        public Integer getInitialConnectionWindowSize() {
            return initialConnectionWindowSize;
        }

        /**
         * Sets the initial flow-control window size of the connection as a whole (HTTP/2 stream
         * 0), i.e. how many response body bytes a server may send across all streams of one
         * connection before the client has to acknowledge them with a {@code WINDOW_UPDATE}.
         * <p>
         * {@code SETTINGS_INITIAL_WINDOW_SIZE} ({@link #setInitialWindowSize(Integer)}) only
         * applies to individual streams. The connection window always starts at the protocol
         * default of 65535 bytes. By default it is raised by twice the amount by which
         * {@code initial-window-size} exceeds 65535 — by that amount once doubling it would
         * exceed 2^31-1 — so that a single stream cannot use up the whole connection window.
         * This property raises the connection window further, to the given number of bytes; it
         * has no effect when the default derived from the stream window is already larger. The
         * value must be at least 65535 and at most 2^31-1; the connection window can only be
         * raised above the protocol default, never lowered.
         *
         * @param initialConnectionWindowSize The connection window size in bytes
         * @throws IllegalArgumentException if the value is out of range
         * @since 5.3.0
         */
        public void setInitialConnectionWindowSize(@ReadableBytes @Nullable Integer initialConnectionWindowSize) {
            if (initialConnectionWindowSize != null && initialConnectionWindowSize < PROTOCOL_DEFAULT_WINDOW_SIZE) {
                throw new IllegalArgumentException("initial-connection-window-size must be at least " + PROTOCOL_DEFAULT_WINDOW_SIZE + " but was " + initialConnectionWindowSize);
            }
            this.initialConnectionWindowSize = initialConnectionWindowSize;
        }
    }

    /**
     * The DNS resolution mode.
     *
     * @since 4.6.0
     */
    public enum DnsResolutionMode {
        /**
         * Default netty resolution implementation. Addresses are resolved before connecting.
         */
        DEFAULT,
        /**
         * No-op resolution implementation. Addresses are resolved internally by the JDK during
         * connection.
         */
        NOOP,
        /**
         * Pick a random resolved record for each connection.
         */
        ROUND_ROBIN,
    }
}
