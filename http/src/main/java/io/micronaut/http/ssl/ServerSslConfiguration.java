/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.http.ssl;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Requires;
import org.jspecify.annotations.Nullable;
import jakarta.inject.Inject;

/**
 * The default {@link SslConfiguration} used for HTTP servers.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@ConfigurationProperties(ServerSslConfiguration.PREFIX)
public class ServerSslConfiguration extends SslConfiguration {
    /**
     * The prefix used to resolve this configuration.
     */
    public static final String PREFIX = "micronaut.server.ssl";

    private @Nullable KeyStoreConfiguration inheritedKeyStore;
    private @Nullable TrustStoreConfiguration inheritedTrustStore;

    private @Nullable String contextName;

    /**
     * Overrides the default constructor and sets {@link #isEnabled()} to true.
     *
     * @param defaultSslConfiguration The default SSL config
     * @param defaultKeyConfiguration The default key config
     * @param defaultKeyStoreConfiguration The default keystore config
     * @param defaultTrustStoreConfiguration The Default truststore config
     */
    @Inject
    public ServerSslConfiguration(
            DefaultSslConfiguration defaultSslConfiguration,
            DefaultSslConfiguration.DefaultKeyConfiguration defaultKeyConfiguration,
            DefaultSslConfiguration.DefaultKeyStoreConfiguration defaultKeyStoreConfiguration,
            SslConfiguration.TrustStoreConfiguration defaultTrustStoreConfiguration) {
        readExisting(defaultSslConfiguration, defaultKeyConfiguration, defaultKeyStoreConfiguration, defaultTrustStoreConfiguration);
        this.inheritedKeyStore = defaultKeyStoreConfiguration;
        this.inheritedTrustStore = defaultTrustStoreConfiguration;
    }

    /**
     * Constructs the default server SSL configuration.
     */
    public ServerSslConfiguration() {
    }

    /**
     * Name of a {@link javax.net.ssl.SSLContext} bean to serve with, instead of the configured key and trust
     * material. The client authentication mode, protocols and ciphers still apply, and ALPN is negotiated for
     * HTTP/2. A context set with {@link #setSslContext(javax.net.ssl.SSLContext)} takes precedence.
     *
     * @return the bean name, or {@code null}
     * @since 5.3.0
     */
    public @Nullable String getContextName() {
        return contextName;
    }

    /**
     * Name of a {@link javax.net.ssl.SSLContext} bean to serve with, instead of the configured key and trust
     * material. The client authentication mode, protocols and ciphers still apply, and ALPN is negotiated for
     * HTTP/2. A context set with {@link #setSslContext(javax.net.ssl.SSLContext)} takes precedence.
     *
     * @param contextName the bean name, or {@code null}
     * @since 5.3.0
     */
    public void setContextName(@Nullable String contextName) {
        this.contextName = contextName;
    }

    /**
     * Sets the key configuration.
     *
     * @param keyConfiguration The key configuration.
     */
    @Inject
    void setKey(@Nullable DefaultKeyConfiguration keyConfiguration) {
        if (keyConfiguration != null) {
            super.setKey(keyConfiguration);
        }
    }

    /**
     * Sets the key store. Without a path, the store of {@code micronaut.ssl} stays in use, and
     * the settings given here take precedence over its other settings.
     *
     * @param keyStoreConfiguration The key store configuration
     */
    @Inject
    @SuppressWarnings("unused")
    void setKeyStore(@Nullable DefaultKeyStoreConfiguration keyStoreConfiguration) {
        if (keyStoreConfiguration != null) {
            if (inheritedKeyStore != null) {
                keyStoreConfiguration.inheritFrom(inheritedKeyStore);
            }
            super.setKeyStore(keyStoreConfiguration);
        }
    }

    /**
     * Sets trust store configuration. Without a path, the store of {@code micronaut.ssl} stays in use, and
     * the settings given here take precedence over its other settings.
     *
     * @param trustStore The trust store configuration
     */
    @Inject
    @SuppressWarnings("unused")
    void setTrustStore(@Nullable DefaultTrustStoreConfiguration trustStore) {
        if (trustStore != null) {
            if (inheritedTrustStore != null) {
                trustStore.inheritFrom(inheritedTrustStore);
            }
            super.setTrustStore(trustStore);
        }
    }

    /**
     * Sets the SSL port. Default value ({@value SslConfiguration#DEFAULT_PORT}).
     *
     * @param port The port
     * @deprecated Please use {@code micronaut.server.ssl.port} instead ({@link ServerSslConfiguration#setPort(int)}).
     */
    @Override
    @Deprecated
    @SuppressWarnings("deprecation")
    public void setPort(int port) {
        this.port = port;
    }

    /**
     * Sets whether to build a self-signed certificate. Default value ({@value SslConfiguration#DEFAULT_BUILDSELFSIGNED}).
     *
     * @param buildSelfSigned True if a certificate should be built
     */
    @Override
    @SuppressWarnings("deprecation")
    public void setBuildSelfSigned(boolean buildSelfSigned) {
        this.buildSelfSigned = buildSelfSigned;
    }

    /**
     * The default {@link io.micronaut.http.ssl.SslConfiguration.KeyConfiguration}.
     */
    @SuppressWarnings("WeakerAccess")
    @ConfigurationProperties(KeyConfiguration.PREFIX)
    @Requires(property = ServerSslConfiguration.PREFIX + "." + KeyConfiguration.PREFIX)
    public static class DefaultKeyConfiguration extends KeyConfiguration {
    }

    /**
     * The default {@link io.micronaut.http.ssl.SslConfiguration.KeyStoreConfiguration}.
     */
    @SuppressWarnings("WeakerAccess")
    @ConfigurationProperties(KeyStoreConfiguration.PREFIX)
    @Requires(property = ServerSslConfiguration.PREFIX + "." + KeyStoreConfiguration.PREFIX)
    public static class DefaultKeyStoreConfiguration extends KeyStoreConfiguration {

    }

    /**
     * The default {@link io.micronaut.http.ssl.SslConfiguration.TrustStoreConfiguration}.
     */
    @SuppressWarnings("WeakerAccess")
    @ConfigurationProperties(TrustStoreConfiguration.PREFIX)
    @Requires(property = ServerSslConfiguration.PREFIX + "." + TrustStoreConfiguration.PREFIX)
    public static class DefaultTrustStoreConfiguration extends TrustStoreConfiguration {

    }
}
