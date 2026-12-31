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

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.EachProperty;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.http.context.ClientContextPathProvider;
import io.micronaut.http.ssl.AbstractClientSslConfiguration;
import io.micronaut.http.ssl.PqcPolicy;
import io.micronaut.http.ssl.SslConfiguration;
import io.micronaut.http.client.loadbalance.OutlierDetectionConfiguration;
import io.micronaut.http.client.limit.ClientConcurrencyLimiter;
import io.micronaut.runtime.ApplicationConfiguration;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static io.micronaut.http.client.ServiceHttpClientConfiguration.PREFIX;

/**
 * Allows defining HTTP client configurations via the {@code micronaut.http.services} setting.
 *
 * @author graemerocher
 * @since 1.0
 */
@EachProperty(value = PREFIX, excludes = "addressPolicy")
public class ServiceHttpClientConfiguration extends HttpClientConfiguration implements ClientContextPathProvider {

    /**
     * Prefix for HTTP Client settings.
     */
    public static final String PREFIX = "micronaut.http.services";

    /**
     * The default health check uri.
     */
    @SuppressWarnings("WeakerAccess")
    public static final String DEFAULT_HEALTHCHECKURI = "/health";

    /**
     * The default health check value.
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_HEALTHCHECK = false;

    /**
     * The default health check interval in seconds.
     */
    @SuppressWarnings("WeakerAccess")
    public static final long DEFAULT_HEALTHCHECKINTERVAL_SECONDS = 30;

    private final String serviceId;
    private final ServiceConnectionPoolConfiguration connectionPoolConfiguration;
    private final ServiceWebSocketCompressionConfiguration webSocketCompressionConfiguration;
    private final ServiceHttp2ClientConfiguration http2Configuration;
    private final ServiceOutlierDetectionConfiguration outlierDetection;
    private List<URI> urls = Collections.emptyList();
    private String healthCheckUri = DEFAULT_HEALTHCHECKURI;
    private boolean healthCheck = DEFAULT_HEALTHCHECK;
    private Duration healthCheckInterval = Duration.ofSeconds(DEFAULT_HEALTHCHECKINTERVAL_SECONDS);
    private HealthCheckAllUnhealthy healthCheckAllUnhealthy = HealthCheckAllUnhealthy.USE_ALL;
    @Nullable
    private String path;
    @Nullable
    private String loadBalancerStrategy;
    @Nullable
    private String loadBalancerKeyHeader;
    private int maxConcurrentRequests;
    private final AtomicReference<@Nullable ClientConcurrencyLimiter> concurrencyLimiter = new AtomicReference<>();
    private boolean concurrencyLimitUsed;

    /**
     * Creates a new client configuration for the given service ID.
     *
     * @param serviceId The service id
     * @param connectionPoolConfiguration The connection pool configuration
     * @param sslConfiguration The SSL configuration
     * @param applicationConfiguration The application configuration
     */
    public ServiceHttpClientConfiguration(
            @Parameter String serviceId,
            @Nullable ServiceConnectionPoolConfiguration connectionPoolConfiguration,
            @Nullable ServiceSslClientConfiguration sslConfiguration,
            ApplicationConfiguration applicationConfiguration) {
        super(applicationConfiguration);
        this.serviceId = serviceId;
        if (sslConfiguration != null) {
            setSslConfiguration(sslConfiguration);
        }
        if (connectionPoolConfiguration != null) {
            this.connectionPoolConfiguration = connectionPoolConfiguration;
        } else {
            this.connectionPoolConfiguration = new ServiceConnectionPoolConfiguration();
        }
        this.webSocketCompressionConfiguration = new ServiceWebSocketCompressionConfiguration();
        this.http2Configuration = new ServiceHttp2ClientConfiguration();
        this.outlierDetection = new ServiceOutlierDetectionConfiguration();
    }

    /**
     * Creates a new client configuration for the given service ID.
     *
     * @param serviceId The service id
     * @param connectionPoolConfiguration The connection pool configuration
     * @param sslConfiguration The SSL configuration
     * @param defaultHttpClientConfiguration The default HTTP client configuration
     * @deprecated Use {@link #ServiceHttpClientConfiguration(String, ServiceConnectionPoolConfiguration, ServiceWebSocketCompressionConfiguration, ServiceHttp2ClientConfiguration, ServiceSslClientConfiguration, HttpClientConfiguration)} instead.
     */
    @Deprecated(since = "4.3.0")
    public ServiceHttpClientConfiguration(
            @Parameter String serviceId,
            @Nullable ServiceConnectionPoolConfiguration connectionPoolConfiguration,
            @Nullable ServiceSslClientConfiguration sslConfiguration,
            HttpClientConfiguration defaultHttpClientConfiguration) {
        this(serviceId, connectionPoolConfiguration, new ServiceWebSocketCompressionConfiguration(), sslConfiguration, defaultHttpClientConfiguration);
    }

    /**
     * Creates a new client configuration for the given service ID.
     *
     * @param serviceId The service id
     * @param connectionPoolConfiguration The connection pool configuration
     * @param webSocketCompressionConfiguration The WebSocket compression configuration
     * @param sslConfiguration The SSL configuration
     * @param defaultHttpClientConfiguration The default HTTP client configuration
     * @deprecated Use {@link #ServiceHttpClientConfiguration(String, ServiceConnectionPoolConfiguration, ServiceWebSocketCompressionConfiguration, ServiceHttp2ClientConfiguration, ServiceSslClientConfiguration, HttpClientConfiguration)} instead.
     */
    @Deprecated(since = "4.6.0")
    public ServiceHttpClientConfiguration(
        @Parameter String serviceId,
        @Nullable ServiceConnectionPoolConfiguration connectionPoolConfiguration,
        @Nullable ServiceWebSocketCompressionConfiguration webSocketCompressionConfiguration,
        @Nullable ServiceSslClientConfiguration sslConfiguration,
        HttpClientConfiguration defaultHttpClientConfiguration) {
        this(serviceId, connectionPoolConfiguration, webSocketCompressionConfiguration, null, sslConfiguration, defaultHttpClientConfiguration);
    }

    /**
     * Creates a new client configuration for the given service ID.
     *
     * @param serviceId The service id
     * @param connectionPoolConfiguration The connection pool configuration
     * @param webSocketCompressionConfiguration The WebSocket compression configuration
     * @param http2Configuration The HTTP/2 configuration
     * @param sslConfiguration The SSL configuration
     * @param defaultHttpClientConfiguration The default HTTP client configuration
     */
    @Deprecated(since = "5.3.0")
    public ServiceHttpClientConfiguration(
            @Parameter String serviceId,
            @Nullable ServiceConnectionPoolConfiguration connectionPoolConfiguration,
            @Nullable ServiceWebSocketCompressionConfiguration webSocketCompressionConfiguration,
            ServiceHttpClientConfiguration.@Nullable ServiceHttp2ClientConfiguration http2Configuration,
            @Nullable ServiceSslClientConfiguration sslConfiguration,
            HttpClientConfiguration defaultHttpClientConfiguration) {
        this(serviceId, connectionPoolConfiguration, webSocketCompressionConfiguration, http2Configuration, sslConfiguration, null, defaultHttpClientConfiguration);
    }

    /**
     * Creates a new client configuration for the given service ID.
     *
     * @param serviceId                         The service id
     * @param connectionPoolConfiguration       The connection pool configuration
     * @param webSocketCompressionConfiguration The WebSocket compression configuration
     * @param http2Configuration                The HTTP/2 configuration
     * @param sslConfiguration                  The SSL configuration
     * @param outlierDetection                  The outlier detection configuration
     * @param defaultHttpClientConfiguration    The default HTTP client configuration
     * @since 5.3.0
     */
    @Inject
    public ServiceHttpClientConfiguration(
            @Parameter String serviceId,
            @Nullable ServiceConnectionPoolConfiguration connectionPoolConfiguration,
            @Nullable ServiceWebSocketCompressionConfiguration webSocketCompressionConfiguration,
            ServiceHttpClientConfiguration.@Nullable ServiceHttp2ClientConfiguration http2Configuration,
            @Nullable ServiceSslClientConfiguration sslConfiguration,
            @Nullable ServiceOutlierDetectionConfiguration outlierDetection,
            HttpClientConfiguration defaultHttpClientConfiguration) {
        super(defaultHttpClientConfiguration);
        this.outlierDetection = outlierDetection != null ? outlierDetection : new ServiceOutlierDetectionConfiguration();
        this.serviceId = serviceId;
        if (sslConfiguration != null) {
            sslConfiguration.inheritUnset(serviceId, defaultHttpClientConfiguration.getSslConfiguration());
            setSslConfiguration(sslConfiguration);
        }
        this.connectionPoolConfiguration = connectionPoolConfiguration == null ?
                new ServiceConnectionPoolConfiguration(defaultHttpClientConfiguration) : connectionPoolConfiguration;
        this.webSocketCompressionConfiguration = Objects.requireNonNullElseGet(webSocketCompressionConfiguration, ServiceWebSocketCompressionConfiguration::new);
        this.http2Configuration = http2Configuration == null ?
                new ServiceHttp2ClientConfiguration(defaultHttpClientConfiguration) : http2Configuration;
    }

    /**
     * The service id.
     *
     * @return The ID of the service
     */
    public String getServiceId() {
        return serviceId;
    }

    /**
     * The URLs.
     *
     * @return The URLs of the service
     */
    public List<URI> getUrls() {
        return urls;
    }

    /**
     * Sets the URIs of the service.
     *
     * @param urls The URIs
     */
    public void setUrls(List<URI> urls) {
        if (CollectionUtils.isNotEmpty(urls)) {
            this.urls = urls;
        }
    }

    /**
     * Sets the URL of the service.
     *
     * @param url The URI
     */
    public void setUrl(URI url) {
        if (url != null) {
            this.urls = Collections.singletonList(url);
        }
    }

    /**
     * The URI to check the service for health status.
     *
     * @return The health status uri
     */
    public String getHealthCheckUri() {
        return healthCheckUri;
    }

    /**
     * Sets the health check URI. Default value ({@value #DEFAULT_HEALTHCHECKURI}).
     *
     * @param healthCheckUri The health check URI
     */
    public void setHealthCheckUri(String healthCheckUri) {
        this.healthCheckUri = healthCheckUri;
    }

    /**
     * Whether the service health should be checked: the load balancer of the service probes
     * the {@link #getHealthCheckUri() health check URI} of each of its instances, configured
     * with {@code urls} or found by a discovery client, and leaves out of the selection an
     * instance that fails, unless every instance does.
     *
     * @return True if the health should be checked
     */
    public boolean isHealthCheck() {
        return healthCheck;
    }

    /**
     * Sets whether the service health should be checked. Default value ({@value #DEFAULT_HEALTHCHECK}).
     * @param healthCheck True if the health should be checked
     */
    public void setHealthCheck(boolean healthCheck) {
        this.healthCheck = healthCheck;
    }

    /**
     * The context path to use for requests.
     *
     * @return The context path
     */
    public Optional<String> getPath() {
        return Optional.ofNullable(path);
    }

    /**
     * Sets the context path to use for requests.
     *
     * @param path The context path
     */
    public void setPath(String path) {
        this.path = path;
    }

    @Override
    public Optional<String> getContextPath() {
        return getPath();
    }

    /**
     * The default duration to check health status.
     *
     * @return The duration
     */
    public Duration getHealthCheckInterval() {
        return healthCheckInterval;
    }

    /**
     * Sets the default duration to check health status. Default value ({@value #DEFAULT_HEALTHCHECKINTERVAL_SECONDS} seconds).
     *
     * @param healthCheckInterval The duration
     */
    public void setHealthCheckInterval(Duration healthCheckInterval) {
        if (healthCheckInterval != null) {
            this.healthCheckInterval = healthCheckInterval;
        }
    }

    /**
     * Uses the TLS configuration of the connection to the HTTP proxy of this service, when
     * configured. Otherwise the one of the default client applies.
     *
     * @param proxySslConfiguration The provider of the proxy TLS configuration, present when configured
     * @since 5.3.0
     */
    @Inject
    public void setServiceProxySslConfiguration(BeanProvider<ServiceProxySslClientConfiguration> proxySslConfiguration) {
        proxySslConfiguration.ifPresent(this::setProxySslConfiguration);
    }

    @Override
    public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
        return connectionPoolConfiguration;
    }

    @Override
    public WebSocketCompressionConfiguration getWebSocketCompressionConfiguration() {
        return webSocketCompressionConfiguration;
    }

    @Override
    public ServiceHttp2ClientConfiguration getHttp2Configuration() {
        return http2Configuration;
    }

    /**
     * What the load balancer of the service does when the health check finds every instance
     * unhealthy: use all of them anyway ({@link HealthCheckAllUnhealthy#USE_ALL}, the default),
     * or none ({@link HealthCheckAllUnhealthy#NONE}), so that requests fail at once with no
     * available instance.
     *
     * @return The policy
     * @since 5.3.0
     */
    public HealthCheckAllUnhealthy getHealthCheckAllUnhealthy() {
        return healthCheckAllUnhealthy;
    }

    /**
     * Sets what the load balancer does when every instance is unhealthy. Default value
     * {@link HealthCheckAllUnhealthy#USE_ALL}.
     *
     * @param healthCheckAllUnhealthy The policy, or {@code null} to keep the current one
     * @since 5.3.0
     */
    public void setHealthCheckAllUnhealthy(@Nullable HealthCheckAllUnhealthy healthCheckAllUnhealthy) {
        if (healthCheckAllUnhealthy != null) {
            this.healthCheckAllUnhealthy = healthCheckAllUnhealthy;
        }
    }

    /**
     * The outlier detection of the service: whether an instance that keeps failing stops being
     * selected for a while.
     *
     * @return The outlier detection configuration
     * @since 5.3.0
     */
    public OutlierDetectionConfiguration getOutlierDetection() {
        return outlierDetection;
    }

    /**
     * How the load balancer of the service picks among its available instances: a built-in
     * {@link io.micronaut.http.client.loadbalance.LoadBalancerStrategy strategy}
     * ({@code round-robin}, {@code random}, {@code p2c}, {@code weighted}, {@code sticky}) or the
     * name of a strategy bean. Defaults to {@code null}, round robin.
     *
     * @return The name of the strategy, or {@code null}
     * @since 5.3.0
     */
    public @Nullable String getLoadBalancerStrategy() {
        return loadBalancerStrategy;
    }

    /**
     * @param loadBalancerStrategy See {@link #getLoadBalancerStrategy()}
     * @since 5.3.0
     */
    public void setLoadBalancerStrategy(@Nullable String loadBalancerStrategy) {
        this.loadBalancerStrategy = loadBalancerStrategy;
    }

    /**
     * The request header that holds the
     * {@link io.micronaut.http.client.loadbalance.LoadBalancerKey key} of a request for the
     * load balancer, e.g. a session id for the {@code sticky} strategy, when the request has no
     * key attribute. Defaults to {@code null}, none.
     *
     * @return The name of the header, or {@code null}
     * @since 5.3.0
     */
    @Experimental
    public @Nullable String getLoadBalancerKeyHeader() {
        return loadBalancerKeyHeader;
    }

    /**
     * @param loadBalancerKeyHeader See {@link #getLoadBalancerKeyHeader()}
     * @since 5.3.0
     */
    @Experimental
    public void setLoadBalancerKeyHeader(@Nullable String loadBalancerKeyHeader) {
        this.loadBalancerKeyHeader = loadBalancerKeyHeader;
    }

    /**
     * The maximum number of exchanges of this service in flight at once, across all its
     * connections and HTTP/2 streams, counted from the selection of an instance until the response
     * body is done, also through the redirects it follows. An exchange over the cap fails at once
     * with a {@link io.micronaut.http.client.exceptions.ConcurrencyLimitExceededException}.
     * {@code 0}, the default, disables the cap. Requests with an absolute URI are counted too.
     *
     * @return The maximum number of exchanges in flight, or {@code 0} for no cap
     * @since 5.3.0
     */
    @Experimental
    public int getMaxConcurrentRequests() {
        return maxConcurrentRequests;
    }

    /**
     * @param maxConcurrentRequests The maximum number of exchanges in flight, or {@code 0} for no cap
     * @since 5.3.0
     */
    @Experimental
    public void setMaxConcurrentRequests(int maxConcurrentRequests) {
        if (maxConcurrentRequests < 0) {
            throw new IllegalArgumentException("max-concurrent-requests must not be negative: " + maxConcurrentRequests);
        }
        synchronized (concurrencyLimiter) {
            if (concurrencyLimitUsed && maxConcurrentRequests != this.maxConcurrentRequests) {
                // clients hold the limiter: a different cap would not apply to all of them
                throw new IllegalStateException("max-concurrent-requests cannot change once the clients of the service use it");
            }
            this.maxConcurrentRequests = maxConcurrentRequests;
        }
    }

    /**
     * The limiter of {@link #getMaxConcurrentRequests()}, shared by all the clients of this
     * service, created on first use. Its state can be read by a metrics module. The maximum
     * cannot change once it was looked up.
     *
     * @return The limiter, or {@code null} if there is no cap
     * @since 5.3.0
     */
    @Experimental
    public @Nullable ClientConcurrencyLimiter getConcurrencyLimiter() {
        synchronized (concurrencyLimiter) {
            concurrencyLimitUsed = true;
            if (maxConcurrentRequests <= 0) {
                return null;
            }
            ClientConcurrencyLimiter limiter = concurrencyLimiter.get();
            if (limiter == null) {
                limiter = new ClientConcurrencyLimiter(serviceId, maxConcurrentRequests);
                concurrencyLimiter.set(limiter);
            }
            return limiter;
        }
    }

    /**
     * What the load balancer of a service does when its health check finds every instance
     * unhealthy, see {@link #getHealthCheckAllUnhealthy()}.
     *
     * @since 5.3.0
     */
    public enum HealthCheckAllUnhealthy {
        /**
         * Use every instance anyway, as the panic mode of Envoy does: requests are still tried
         * rather than failing at once. The default.
         */
        USE_ALL,
        /**
         * Use no instance: requests fail at once with no available instance, as they did when
         * the health check removed every configured URL.
         */
        NONE
    }

    /**
     * The default connection pool configuration.
     */
    @ConfigurationProperties(ConnectionPoolConfiguration.PREFIX)
    public static class ServiceConnectionPoolConfiguration extends ConnectionPoolConfiguration {
        /**
         * Default constructor.
         */
        public ServiceConnectionPoolConfiguration() {
        }

        /**
         * Creates a service configuration initialized from the default HTTP client configuration.
         *
         * @param defaultConfiguration The default HTTP client configuration
         */
        @Inject
        public ServiceConnectionPoolConfiguration(HttpClientConfiguration defaultConfiguration) {
            super(defaultConfiguration.getConnectionPoolConfiguration());
        }
    }

    /**
     * The outlier detection configuration of the service.
     *
     * @since 5.3.0
     */
    @ConfigurationProperties(OutlierDetectionConfiguration.PREFIX)
    public static class ServiceOutlierDetectionConfiguration extends OutlierDetectionConfiguration {
    }

    /**
     * The default WebSocket compression configuration.
     */
    @ConfigurationProperties(WebSocketCompressionConfiguration.PREFIX)
    public static class ServiceWebSocketCompressionConfiguration extends WebSocketCompressionConfiguration {
    }

    /**
     * The service HTTP/2 configuration.
     */
    @ConfigurationProperties(Http2ClientConfiguration.PREFIX)
    public static class ServiceHttp2ClientConfiguration extends Http2ClientConfiguration {
        /**
         * Default constructor.
         */
        public ServiceHttp2ClientConfiguration() {
        }

        /**
         * Creates a service configuration initialized from the default HTTP client configuration.
         *
         * @param defaultConfiguration The default HTTP client configuration
         */
        @Inject
        public ServiceHttp2ClientConfiguration(HttpClientConfiguration defaultConfiguration) {
            super(defaultConfiguration.getHttp2Configuration());
        }
    }

    /**
     * The SSL configuration of this service. Key material, trust material and handshake settings that it does not
     * set are taken from the SSL configuration of the default client, unless {@link #isInherit()} is {@code false}.
     */
    @ConfigurationProperties("ssl")
    public static class ServiceSslClientConfiguration extends AbstractClientSslConfiguration {

        /**
         * The default value of {@link #isInherit()}.
         *
         * @since 5.3.4
         */
        public static final boolean DEFAULT_INHERIT = true;

        private static final Logger LOG = LoggerFactory.getLogger(ServiceSslClientConfiguration.class);

        private boolean inherit = DEFAULT_INHERIT;
        private boolean pqcPolicySet;

        public ServiceSslClientConfiguration() {
            // Enable by default, like ClientSslConfiguration; otherwise a per-service ssl block leaves SSL disabled.
            setEnabled(true);
        }

        /**
         * @return Whether settings this service does not set are taken from {@code micronaut.http.client.ssl}.
         * Default value ({@value #DEFAULT_INHERIT}).
         * @since 5.3.4
         */
        public boolean isInherit() {
            return inherit;
        }

        /**
         * Whether the key material, trust material and handshake settings this service does not set are taken from
         * {@code micronaut.http.client.ssl}. Set it to {@code false} to configure the service on its own, for
         * example to use the default trust store of the JVM although the other clients use a private one.
         * Default value ({@value #DEFAULT_INHERIT}).
         *
         * @param inherit Whether to inherit unset settings
         * @since 5.3.4
         */
        public void setInherit(boolean inherit) {
            this.inherit = inherit;
        }

        @Override
        public void setPqcPolicy(@Nullable PqcPolicy pqcPolicy) {
            // an explicit "none" must not be replaced by the policy of the default client
            pqcPolicySet = pqcPolicy != null;
            super.setPqcPolicy(pqcPolicy);
        }

        /**
         * Take what this configuration does not set from the SSL configuration of the default client. Trust
         * material, key material and handshake settings are each inherited as a unit, because parts of two
         * configurations may not fit together.
         *
         * @param serviceId The service id, for log messages
         * @param global    The SSL configuration of the default client
         */
        void inheritUnset(String serviceId, SslConfiguration global) {
            if (!inherit) {
                return;
            }
            // a provider name takes precedence over paths
            MaterialSource ownTrust = getTrustName() != null ? MaterialSource.PROVIDER
                : getTrustStore().getPath().isPresent() || isInsecureTrustAllCertificates() ? MaterialSource.PATH
                : MaterialSource.NONE;
            MaterialSource ownKey = getKeyName() != null ? MaterialSource.PROVIDER
                : hasPath(getKeyStore()) ? MaterialSource.PATH
                : MaterialSource.NONE;

            // a ready context replaces all key and trust material
            if (getSslContext() == null) {
                if (ownTrust == MaterialSource.NONE) {
                    inheritTrust(serviceId, global, ownKey);
                }
                if (ownKey == MaterialSource.NONE) {
                    inheritKey(serviceId, global, ownTrust);
                }
                if (ownTrust == MaterialSource.NONE && ownKey == MaterialSource.NONE) {
                    setSslContext(global.getSslContext());
                }
            }
            if (getHostnameVerifier() == null && global instanceof AbstractClientSslConfiguration globalClient) {
                setHostnameVerifier(globalClient.getHostnameVerifier());
            }
            if (!pqcPolicySet && getProtocols().isEmpty() && getCiphers().isEmpty() && getKeyExchangeGroups().isEmpty()) {
                global.getProtocols().map(String[]::clone).ifPresent(this::setProtocols);
                global.getCiphers().map(String[]::clone).ifPresent(this::setCiphers);
                global.getKeyExchangeGroups().map(String[]::clone).ifPresent(this::setKeyExchangeGroups);
                super.setPqcPolicy(global.getPqcPolicy());
            }
        }

        private static boolean hasPath(KeyStoreConfiguration keyStore) {
            return keyStore.getPath().isPresent() || keyStore.getKeyPath() != null || keyStore.getCertificatePath() != null;
        }

        private void inheritTrust(String serviceId, SslConfiguration global, MaterialSource ownKey) {
            // certificate providers and path-based stores are alternatives, don't mix them
            if (global.getTrustName() != null) {
                if (ownKey == MaterialSource.PATH) {
                    LOG.warn("Service '{}' has its own path-based key store, so it does not inherit micronaut.http.client.ssl.trust-name. Configure the trust material of the service explicitly.", serviceId);
                } else {
                    setTrustName(global.getTrustName());
                }
            }
            TrustStoreConfiguration globalTrustStore = global.getTrustStore();
            if (ownKey == MaterialSource.PROVIDER && getTrustName() == null) {
                if (globalTrustStore.getPath().isPresent()) {
                    LOG.warn("Service '{}' has its own key-name, so it does not inherit micronaut.http.client.ssl.trust-store. Configure a trust-name for the service.", serviceId);
                }
            } else {
                setTrustStore(mergeTrustStore(getTrustStore(), globalTrustStore));
            }
        }

        private void inheritKey(String serviceId, SslConfiguration global, MaterialSource ownTrust) {
            // see inheritTrust
            setKey(mergeKey(getKey(), global.getKey()));
            if (global.getKeyName() != null) {
                if (ownTrust == MaterialSource.PATH) {
                    LOG.warn("Service '{}' has its own path-based trust settings, so it does not inherit micronaut.http.client.ssl.key-name. Configure the key material of the service explicitly.", serviceId);
                } else {
                    setKeyName(global.getKeyName());
                }
            }
            if (ownTrust == MaterialSource.PROVIDER && getKeyName() == null) {
                if (hasPath(global.getKeyStore())) {
                    LOG.warn("Service '{}' has its own trust-name, so it does not inherit micronaut.http.client.ssl.key-store. Configure a key-name for the service.", serviceId);
                }
            } else {
                setKeyStore(mergeKeyStore(getKeyStore(), global.getKeyStore()));
            }
        }

        private static TrustStoreConfiguration mergeTrustStore(TrustStoreConfiguration own, TrustStoreConfiguration global) {
            TrustStoreConfiguration merged = new TrustStoreConfiguration();
            global.getPath().ifPresent(merged::setPath);
            own.getPassword().or(global::getPassword).ifPresent(merged::setPassword);
            own.getType().or(global::getType).ifPresent(merged::setType);
            own.getProvider().or(global::getProvider).ifPresent(merged::setProvider);
            return merged;
        }

        private static KeyStoreConfiguration mergeKeyStore(KeyStoreConfiguration own, KeyStoreConfiguration global) {
            KeyStoreConfiguration merged = new KeyStoreConfiguration();
            global.getPath().ifPresent(merged::setPath);
            merged.setKeyPath(global.getKeyPath());
            merged.setCertificatePath(global.getCertificatePath());
            own.getPassword().or(global::getPassword).ifPresent(merged::setPassword);
            own.getType().or(global::getType).ifPresent(merged::setType);
            own.getProvider().or(global::getProvider).ifPresent(merged::setProvider);
            return merged;
        }

        private static KeyConfiguration mergeKey(KeyConfiguration own, KeyConfiguration global) {
            KeyConfiguration merged = new KeyConfiguration();
            own.getAlias().or(global::getAlias).ifPresent(merged::setAlias);
            own.getPassword().or(global::getPassword).ifPresent(merged::setPassword);
            return merged;
        }

        /**
         * Where the service configures its own key or trust material.
         */
        private enum MaterialSource {
            NONE,
            PATH,
            PROVIDER
        }

        /**
         * Sets the key configuration.
         *
         * @param keyConfiguration The key configuration.
         */
        void setKey(@Nullable DefaultKeyConfiguration keyConfiguration) {
            if (keyConfiguration != null) {
                super.setKey(keyConfiguration);
            }
        }

        /**
         * Sets the key store.
         *
         * @param keyStoreConfiguration The key store configuration
         */
        void setKeyStore(@Nullable DefaultKeyStoreConfiguration keyStoreConfiguration) {
            if (keyStoreConfiguration != null) {
                super.setKeyStore(keyStoreConfiguration);
            }
        }

        /**
         * Sets trust store configuration.
         *
         * @param trustStore The trust store configuration
         */
        void setTrustStore(@Nullable DefaultTrustStoreConfiguration trustStore) {
            if (trustStore != null) {
                super.setTrustStore(trustStore);
            }
        }

        /**
         * The default {@link io.micronaut.http.ssl.SslConfiguration.KeyConfiguration}.
         */
        @SuppressWarnings("WeakerAccess")
        @ConfigurationProperties(SslConfiguration.KeyConfiguration.PREFIX)
        public static class DefaultKeyConfiguration extends SslConfiguration.KeyConfiguration {
        }

        /**
         * The default {@link io.micronaut.http.ssl.SslConfiguration.KeyStoreConfiguration}.
         */
        @SuppressWarnings("WeakerAccess")
        @ConfigurationProperties(SslConfiguration.KeyStoreConfiguration.PREFIX)
        public static class DefaultKeyStoreConfiguration extends SslConfiguration.KeyStoreConfiguration {
        }

        /**
         * The default {@link io.micronaut.http.ssl.SslConfiguration.TrustStoreConfiguration}.
         */
        @SuppressWarnings("WeakerAccess")
        @ConfigurationProperties(SslConfiguration.TrustStoreConfiguration.PREFIX)
        public static class DefaultTrustStoreConfiguration extends SslConfiguration.TrustStoreConfiguration {
        }
    }

    /**
     * The TLS configuration of the connection to the HTTP proxy of this service, bound from
     * {@code micronaut.http.services.<id>.proxy-ssl}. Configuring it enables TLS to the proxy,
     * unless {@code enabled} is set to {@code false}.
     *
     * @since 5.3.0
     */
    @ConfigurationProperties("proxy-ssl")
    public static class ServiceProxySslClientConfiguration extends AbstractClientSslConfiguration {

        /**
         * Creates the configuration, enabled by default.
         */
        public ServiceProxySslClientConfiguration() {
            setEnabled(true);
        }

        /**
         * Sets the key configuration.
         *
         * @param keyConfiguration The key configuration.
         */
        void setKey(@Nullable ProxyKeyConfiguration keyConfiguration) {
            if (keyConfiguration != null) {
                super.setKey(keyConfiguration);
            }
        }

        /**
         * Sets the key store.
         *
         * @param keyStoreConfiguration The key store configuration
         */
        void setKeyStore(@Nullable ProxyKeyStoreConfiguration keyStoreConfiguration) {
            if (keyStoreConfiguration != null) {
                super.setKeyStore(keyStoreConfiguration);
            }
        }

        /**
         * Sets trust store configuration.
         *
         * @param trustStore The trust store configuration
         */
        void setTrustStore(@Nullable ProxyTrustStoreConfiguration trustStore) {
            if (trustStore != null) {
                super.setTrustStore(trustStore);
            }
        }

        /**
         * The key configuration of the connection to the proxy.
         */
        @ConfigurationProperties(SslConfiguration.KeyConfiguration.PREFIX)
        public static class ProxyKeyConfiguration extends SslConfiguration.KeyConfiguration {
        }

        /**
         * The key store configuration of the connection to the proxy.
         */
        @ConfigurationProperties(SslConfiguration.KeyStoreConfiguration.PREFIX)
        public static class ProxyKeyStoreConfiguration extends SslConfiguration.KeyStoreConfiguration {
        }

        /**
         * The trust store configuration of the connection to the proxy.
         */
        @ConfigurationProperties(SslConfiguration.TrustStoreConfiguration.PREFIX)
        public static class ProxyTrustStoreConfiguration extends SslConfiguration.TrustStoreConfiguration {
        }
    }
}
