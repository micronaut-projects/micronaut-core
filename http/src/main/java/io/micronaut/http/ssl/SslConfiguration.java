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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.Toggleable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/**
 * Configuration properties for SSL handling.
 *
 * @author James Kleeh
 * @since 1.0
 */
public class SslConfiguration implements Toggleable {
    /**
     * The prefix used to resolve this configuration.
     */
    public static final String PREFIX = "micronaut.ssl";

    /**
     * The default enable value.
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_ENABLED = false;

    /**
     * The default port value.
     */
    @SuppressWarnings("WeakerAccess")
    public static final int DEFAULT_PORT = 8443;

    /**
     * The default build self signed value.
     */
    @SuppressWarnings("WeakerAccess")
    public static final boolean DEFAULT_BUILDSELFSIGNED = false;

    /**
     * The default protocol.
     */
    @SuppressWarnings("WeakerAccess")
    public static final String DEFAULT_PROTOCOL = "TLS";

    private static final Logger LOGGER = LoggerFactory.getLogger(SslConfiguration.class);

    private boolean enabled = DEFAULT_ENABLED;
    protected int port = DEFAULT_PORT;
    protected boolean buildSelfSigned = DEFAULT_BUILDSELFSIGNED;
    private KeyConfiguration key = new KeyConfiguration();
    private KeyStoreConfiguration keyStore = new KeyStoreConfiguration();
    private TrustStoreConfiguration trustStore = new TrustStoreConfiguration();
    private @Nullable String keyName;
    private @Nullable String trustName;
    private @Nullable ClientAuthentication clientAuthentication;
    private String @Nullable [] ciphers;
    private String @Nullable [] protocols;
    private String @Nullable [] keyExchangeGroups;
    private PqcPolicy pqcPolicy = PqcPolicy.NONE;
    private String protocol = DEFAULT_PROTOCOL;
    private Duration handshakeTimeout = Duration.ofSeconds(10);
    private boolean preferOpenssl = true;
    private @Nullable SSLContext sslContext;

    /**
     * @return Whether SSL is enabled.
     */
    @Override
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Whether SSL is enabled. Default value ({@value io.micronaut.http.ssl.SslConfiguration#DEFAULT_ENABLED}).
     *
     * @param enabled True if SSL is enabled
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * @return The default SSL port
     */
    public int getPort() {
        return port;
    }

    /**
     * @return Whether to build a self-signed certificate
     */
    public boolean buildSelfSigned() {
        return buildSelfSigned;
    }

    /**
     * @return The type of client authentication
     */
    public Optional<ClientAuthentication> getClientAuthentication() {
        return Optional.ofNullable(clientAuthentication);
    }

    /**
     * @return Which SSL ciphers to use
     */
    public Optional<String[]> getCiphers() {
        return Optional.ofNullable(ciphers);
    }

    /**
     * Which protocols to use. With the {@link PqcPolicy#STRICT strict} post-quantum policy and no
     * configured protocols, this is {@code TLSv1.3} only, because older protocols can complete a
     * handshake without a post-quantum group.
     *
     * @return Which protocols to use
     */
    public Optional<String[]> getProtocols() {
        if (protocols == null && pqcPolicy == PqcPolicy.STRICT) {
            return Optional.of(new String[]{KeyExchangeGroups.TLS_13});
        }
        return Optional.ofNullable(protocols);
    }

    /**
     * The TLS key exchange named groups to enable, in order of preference, for example
     * {@code X25519MLKEM768, x25519, secp256r1}. Put a hybrid post-quantum group first to prefer it
     * while keeping classical groups as a fallback. When not set, the defaults of the TLS
     * implementation apply, unless {@link #getPqcPolicy()} selects its own defaults.
     *
     * @return The key exchange groups, if configured
     * @since 5.3.0
     */
    public Optional<String[]> getKeyExchangeGroups() {
        return Optional.ofNullable(keyExchangeGroups);
    }

    /**
     * The TLS key exchange named groups to enable, in order of preference, for example
     * {@code X25519MLKEM768, x25519, secp256r1}. Put a hybrid post-quantum group first to prefer it
     * while keeping classical groups as a fallback. When not set, the defaults of the TLS
     * implementation apply, unless {@link #getPqcPolicy()} selects its own defaults. Startup fails
     * if the TLS implementation does not support a configured group.
     *
     * @param keyExchangeGroups The key exchange groups
     * @since 5.3.0
     */
    public void setKeyExchangeGroups(String @Nullable [] keyExchangeGroups) {
        this.keyExchangeGroups = keyExchangeGroups;
    }

    /**
     * The post-quantum key exchange policy. Default value is {@link PqcPolicy#NONE}.
     *
     * @return The post-quantum policy
     * @since 5.3.0
     */
    public PqcPolicy getPqcPolicy() {
        return pqcPolicy;
    }

    /**
     * The post-quantum key exchange policy. {@code none} (the default) applies the
     * configured groups, or the TLS implementation defaults, without any post-quantum requirement.
     * {@code relaxed} requires at least one hybrid post-quantum group and keeps classical groups as
     * a fallback. {@code strict} only allows post-quantum groups, so peers without post-quantum
     * support fail the handshake.
     *
     * @param pqcPolicy The post-quantum policy
     * @since 5.3.0
     */
    public void setPqcPolicy(@Nullable PqcPolicy pqcPolicy) {
        this.pqcPolicy = pqcPolicy == null ? PqcPolicy.NONE : pqcPolicy;
    }

    /**
     * @return The configuration for the key
     */
    public KeyConfiguration getKey() {
        return key;
    }

    /**
     * @return The configuration for the key store
     */
    public KeyStoreConfiguration getKeyStore() {
        return keyStore;
    }

    /**
     * @return The configuration for the trust store
     */
    public TrustStoreConfiguration getTrustStore() {
        return trustStore;
    }

    /**
     * Name of a {@link io.micronaut.http.ssl.CertificateProvider} bean that supplies the private key and certificate chain
     * for the SSL context. When set, Micronaut resolves the named provider and subscribes to its keystore updates; when
     * not set, the legacy {@code key}/{@code key-store} configuration is used instead. May be combined with {@code trustName}
     * to also source the trust store from a provider.
     * @return the name of the certificate provider for key material or {@code null}
     */
    public @Nullable String getKeyName() {
        return keyName;
    }

    /**
     * Name of a {@link io.micronaut.http.ssl.CertificateProvider} bean that supplies the private key and certificate chain
     * for the SSL context. When set, Micronaut resolves the named provider and subscribes to its keystore updates; when
     * not set, the legacy {@code key}/{@code key-store} configuration is used instead. May be combined with {@code trustName}
     * to also source the trust store from a provider.
     * @param keyName the name of the certificate provider for key material or {@code null}
     */
    public void setKeyName(@Nullable String keyName) {
        this.keyName = keyName;
    }

    /**
     * Name of a {@link io.micronaut.http.ssl.CertificateProvider} bean that supplies the trust material (trusted certificates)
     * for the SSL context. When set, Micronaut resolves the named provider and subscribes to its keystore updates; when
     * not set, the legacy {@code trust-store} configuration is used instead. May be combined with {@code keyName} to also
     * source the key material from a provider.
     * @return the name of the certificate provider for trust material or {@code null}
     */
    public @Nullable String getTrustName() {
        return trustName;
    }

    /**
     * Name of a {@link io.micronaut.http.ssl.CertificateProvider} bean that supplies the trust material (trusted certificates)
     * for the SSL context. When set, Micronaut resolves the named provider and subscribes to its keystore updates; when
     * not set, the legacy {@code trust-store} configuration is used instead. May be combined with {@code keyName} to also
     * source the key material from a provider.
     * @param trustName the name of the certificate provider for trust material or {@code null}
     */
    public void setTrustName(@Nullable String trustName) {
        this.trustName = trustName;
    }

    /**
     * A ready {@link SSLContext} to use instead of the configured key and trust material. Protocols, ciphers and
     * client authentication still apply, and ALPN is negotiated as for a built context. Only set programmatically.
     * Not supported for HTTP/3.
     *
     * @return the provided context, or {@code null} to build one from the configuration
     * @since 5.3.0
     */
    public @Nullable SSLContext getSslContext() {
        return sslContext;
    }

    /**
     * A ready {@link SSLContext} to use instead of the configured key and trust material. Protocols, ciphers and
     * client authentication still apply, and ALPN is negotiated as for a built context. Not supported for HTTP/3.
     *
     * @param sslContext the context, or {@code null} to build one from the configuration
     * @since 5.3.0
     */
    public void setSslContext(@Nullable SSLContext sslContext) {
        this.sslContext = sslContext;
    }

    /**
     * @return The protocol to use
     */
    public Optional<String> getProtocol() {
        return Optional.ofNullable(protocol);
    }

    /**
     * @return The timeout for the SSL handshake
     */
    public Duration getHandshakeTimeout() {
        return handshakeTimeout;
    }

    /**
     * Sets the SSL port. Default value ({@value io.micronaut.http.ssl.SslConfiguration#DEFAULT_PORT}).
     *
     * @param port The port
     *
     * @deprecated Please use {@code micronaut.server.ssl.port} instead ({@link ServerSslConfiguration#setPort(int)}).
     */
    @Deprecated
    public void setPort(int port) {
        LOGGER.warn("The configuration micronaut.ssl.port is deprecated. Use micronaut.server.ssl.port instead.");
        this.port = port;
    }

    /**
     * Sets whether to build a self-signed certificate. Default value ({@value io.micronaut.http.ssl.SslConfiguration#DEFAULT_BUILDSELFSIGNED}).
     *
     * @param buildSelfSigned True if a certificate should be built
     *
     * @deprecated Please use {@code micronaut.server.ssl.build-self-signed} instead ({@link ServerSslConfiguration#buildSelfSigned()}).
     */
    @Deprecated
    public void setBuildSelfSigned(boolean buildSelfSigned) {
        LOGGER.warn("The configuration micronaut.ssl.build-self-signed is deprecated. Use micronaut.server.ssl.build-self-signed instead.");
        this.buildSelfSigned = buildSelfSigned;
    }

    /**
     * Sets the key configuration.
     * @param key The key configuration
     */
    public void setKey(KeyConfiguration key) {
        if (key != null) {
            this.key = key;
        }
    }

    /**
     * Sets the keystore configuration.
     *
     * @param keyStore The keystore configuration
     */
    public void setKeyStore(KeyStoreConfiguration keyStore) {
        if (keyStore != null) {
            this.keyStore = keyStore;
        }
    }

    /**
     * Sets the trust store configuration.
     *
     * @param trustStore The trust store.
     */
    public void setTrustStore(TrustStoreConfiguration trustStore) {
        this.trustStore = trustStore;
    }

    /**
     * Sets the client authentication mode.
     *
     * @param clientAuthentication The client authentication mode
     */
    public void setClientAuthentication(ClientAuthentication clientAuthentication) {
        this.clientAuthentication = clientAuthentication;
    }

    /**
     * Sets the ciphers to use.
     *
     * @param ciphers The ciphers
     */
    public void setCiphers(String[] ciphers) {
        this.ciphers = ciphers;
    }

    /**
     * Sets the protocols to use.
     *
     * @param protocols The protocols
     */
    public void setProtocols(String[] protocols) {
        this.protocols = protocols;
    }

    /**
     * Sets the protocol to use. Default value ({@value io.micronaut.http.ssl.SslConfiguration#DEFAULT_PROTOCOL}).
     *
     * @param protocol The protocol
     */
    public void setProtocol(String protocol) {
        if (StringUtils.isNotEmpty(protocol)) {
            this.protocol = protocol;
        }
    }

    /**
     * @param handshakeTimeout The timeout for the SSL handshake
     */
    public void setHandshakeTimeout(Duration handshakeTimeout) {
        this.handshakeTimeout = Objects.requireNonNull(handshakeTimeout, "handshakeTimeout");
    }

    /**
     * Whether an OpenSSL-backed TLS implementation should be preferred if it's on the classpath.
     * {@code true} by default.
     *
     * @return Whether OpenSSL should be preferred
     */
    @Experimental
    public boolean isPreferOpenssl() {
        return preferOpenssl;
    }

    /**
     * Whether an OpenSSL-backed TLS implementation should be preferred if it's on the classpath.
     * {@code true} by default.
     *
     * @param preferOpenssl Whether OpenSSL should be preferred
     */
    @Experimental
    public void setPreferOpenssl(boolean preferOpenssl) {
        this.preferOpenssl = preferOpenssl;
    }

    /**
     * Copy the TLS settings of a client or its proxy, including mutable store settings. Internal:
     * use {@code HttpClientConfiguration#copy()} to copy the TLS settings of a client.
     *
     * @param source The TLS settings to copy
     * @return An independent configuration using the same SSL context and hostname verifier
     * @since 5.3.4
     */
    @Internal
    public static SslConfiguration copyOf(SslConfiguration source) {
        SslConfiguration copy;
        if (source instanceof AbstractClientSslConfiguration client) {
            ClientSslConfiguration target = new ClientSslConfiguration();
            target.setInsecureTrustAllCertificates(client.isInsecureTrustAllCertificates());
            target.setEndpointIdentification(client.isEndpointIdentification());
            target.setAllowMissingCloseNotify(client.isAllowMissingCloseNotify());
            target.setHostnameVerifier(client.getHostnameVerifier());
            copy = target;
        } else {
            copy = new SslConfiguration();
        }
        copy.enabled = source.isEnabled();
        copy.port = source.getPort();
        copy.buildSelfSigned = source.buildSelfSigned();
        KeyConfiguration key = source.getKey();
        copy.key.password = key.getPassword().orElse(null);
        copy.key.alias = key.getAlias().orElse(null);
        KeyStoreConfiguration store = source.getKeyStore();
        copy.keyStore.path = store.getPath().orElse(null);
        copy.keyStore.keyPath = store.getKeyPath();
        copy.keyStore.certificatePath = store.getCertificatePath();
        copy.keyStore.password = store.getPassword().orElse(null);
        copy.keyStore.type = store.getType().orElse(null);
        copy.keyStore.provider = store.getProvider().orElse(null);
        TrustStoreConfiguration trust = source.getTrustStore();
        copy.trustStore.path = trust.getPath().orElse(null);
        copy.trustStore.password = trust.getPassword().orElse(null);
        copy.trustStore.type = trust.getType().orElse(null);
        copy.trustStore.provider = trust.getProvider().orElse(null);
        copy.keyName = source.getKeyName();
        copy.trustName = source.getTrustName();
        copy.clientAuthentication = source.getClientAuthentication().orElse(null);
        copy.ciphers = source.getCiphers().map(String[]::clone).orElse(null);
        // getProtocols() derives TLS 1.3 from the strict policy when none are set: keep it derived, not pinned,
        // unless the source returns another list, for example from an overridden getter
        String[] protocols = source.getProtocols().orElse(null);
        boolean derivedProtocols = source.protocols == null
            && source.getPqcPolicy() == PqcPolicy.STRICT
            && Arrays.equals(protocols, new String[]{KeyExchangeGroups.TLS_13});
        copy.protocols = derivedProtocols || protocols == null ? null : protocols.clone();
        copy.keyExchangeGroups = source.getKeyExchangeGroups().map(String[]::clone).orElse(null);
        copy.pqcPolicy = source.getPqcPolicy();
        copy.protocol = source.getProtocol().orElse(DEFAULT_PROTOCOL);
        copy.handshakeTimeout = source.getHandshakeTimeout();
        copy.preferOpenssl = source.isPreferOpenssl();
        copy.sslContext = source.getSslContext();
        return copy;
    }

    /**
     * Reads an existing config.
     *
     * @param defaultSslConfiguration The default SSL config
     * @param defaultKeyConfiguration The default key config
     * @param defaultKeyStoreConfiguration The default keystore config
     * @param defaultTrustStoreConfiguration The Default truststore config
     */
    protected final void readExisting(
            SslConfiguration defaultSslConfiguration,
            KeyConfiguration defaultKeyConfiguration,
            KeyStoreConfiguration defaultKeyStoreConfiguration,
            TrustStoreConfiguration defaultTrustStoreConfiguration) {
        if (defaultKeyConfiguration != null) {
            this.key = defaultKeyConfiguration;
        }
        if (defaultKeyStoreConfiguration != null) {
            this.keyStore = defaultKeyStoreConfiguration;
        }
        if (defaultKeyConfiguration != null) {
            this.trustStore = defaultTrustStoreConfiguration;
        }
        if (defaultSslConfiguration != null) {
            this.port = defaultSslConfiguration.port;
            this.enabled = defaultSslConfiguration.isEnabled();
            this.buildSelfSigned = defaultSslConfiguration.buildSelfSigned;
            if (defaultSslConfiguration.protocols != null) {
                this.protocols = defaultSslConfiguration.protocols;
            }
            defaultSslConfiguration.getProtocol().ifPresent(protocol -> this.protocol = protocol);
            defaultSslConfiguration.getCiphers().ifPresent(ciphers -> this.ciphers = ciphers);
            defaultSslConfiguration.getKeyExchangeGroups().ifPresent(groups -> this.keyExchangeGroups = groups);
            this.pqcPolicy = defaultSslConfiguration.getPqcPolicy();
            defaultSslConfiguration.getClientAuthentication().ifPresent(ca -> this.clientAuthentication = ca);
            this.handshakeTimeout = defaultSslConfiguration.getHandshakeTimeout();
            this.preferOpenssl = defaultSslConfiguration.isPreferOpenssl();
        }
    }

    /**
     * Configuration properties for SSL key.
     */

    public static class KeyConfiguration {
        public static final String PREFIX = "key";
        private @Nullable String password;
        private @Nullable String alias;

        /**
         * @return The password of the key
         */
        public Optional<String> getPassword() {
            return Optional.ofNullable(password);
        }

        /**
         * @return The alias of the key
         */
        public Optional<String> getAlias() {
            return Optional.ofNullable(alias);
        }

        /**
         * Sets the password.
         *
         * @param password The password
         */
        public void setPassword(String password) {
            this.password = password;
        }

        /**
         * Sets the alias.
         *
         * @param alias The alias
         */
        public void setAlias(String alias) {
            this.alias = alias;
        }
    }

    /**
     * Configuration properties for SSL key store.
     */
    public static class KeyStoreConfiguration {
        public static final String PREFIX = "key-store";
        private @Nullable String path;
        private @Nullable String keyPath;
        private @Nullable String certificatePath;
        private @Nullable String password;
        private @Nullable String type;
        private @Nullable String provider;
        private @Nullable KeyStoreConfiguration inherited;

        /**
         * The path to the key store (typically .jks). Can also point to a PEM file containing
         * a private key followed by the X.509 trust chain. Can use {@code classpath:},
         * {@code file:}, {@code string:} or {@code base64:}.
         *
         * @return The resource containing the key store
         */
        public Optional<String> getPath() {
            return Optional.ofNullable(path).or(() -> inherited().flatMap(KeyStoreConfiguration::getPath));
        }

        /**
         * @return The password to the keyStore
         */
        public Optional<String> getPassword() {
            return Optional.ofNullable(password).or(() -> inherited().flatMap(KeyStoreConfiguration::getPassword));
        }

        /**
         * @return The key store type
         */
        public Optional<String> getType() {
            return Optional.ofNullable(type).or(() -> inherited().flatMap(KeyStoreConfiguration::getType));
        }

        /**
         * @return Provider for the key store.
         */
        public Optional<String> getProvider() {
            return Optional.ofNullable(provider).or(() -> inherited().flatMap(KeyStoreConfiguration::getProvider));
        }

        /**
         * The path to the key store (typically .jks). Can also point to a PEM file containing
         * a private key followed by the X.509 trust chain. Can use {@code classpath:},
         * {@code file:}, {@code string:} or {@code base64:}.
         *
         * @param path The resource containing the key store
         */
        public void setPath(String path) {
            this.path = path;
        }

        /**
         * Sets the password to use for the keystore.
         *
         * @param password The password
         */
        public void setPassword(String password) {
            this.password = password;
        }

        /**
         * Sets the type of keystore.
         *
         * @param type The keystore type
         */
        public void setType(String type) {
            this.type = type;
        }

        /**
         * Sets the keystore provider name.
         *
         * @param provider The provider
         */
        public void setProvider(String provider) {
            this.provider = provider;
        }

        /**
         * A path to a PEM file containing the private key of the server. Can use
         * {@code classpath:}, {@code file:}, {@code string:} or {@code base64:}. Cannot be set at
         * the same time as the {@code path} property.
         *
         * @return The key path
         * @since 4.10.0
         */
        @Nullable
        public String getKeyPath() {
            return keyPath != null ? keyPath : inherited().map(KeyStoreConfiguration::getKeyPath).orElse(null);
        }

        /**
         * A path to a PEM file containing the private key. Can use
         * {@code classpath:}, {@code file:}, {@code string:} or {@code base64:}. Cannot be set at
         * the same time as the {@code path} property.
         *
         * @param keyPath The key path
         * @since 4.10.0
         */
        public void setKeyPath(@Nullable String keyPath) {
            this.keyPath = keyPath;
        }

        /**
         * A path to a PEM file containing the certificate chain. Can use
         * {@code classpath:}, {@code file:}, {@code string:} or {@code base64:}. Cannot be set at
         * the same time as the {@code path} property.
         *
         * @return The certificate chain path
         * @since 4.10.0
         */
        @Nullable
        public String getCertificatePath() {
            return certificatePath != null ? certificatePath : inherited().map(KeyStoreConfiguration::getCertificatePath).orElse(null);
        }

        /**
         * A path to a PEM file containing the certificate chain. Can use
         * {@code classpath:}, {@code file:}, {@code string:} or {@code base64:}. Cannot be set at
         * the same time as the {@code path} property.
         *
         * @param certificatePath The certificate chain path
         * @since 4.10.0
         */
        public void setCertificatePath(@Nullable String certificatePath) {
            this.certificatePath = certificatePath;
        }

        /**
         * Use the settings of another key store for what this one does not set, as long as this one sets no path.
         * With a path, nothing is inherited, because the other settings belong to a different file. The other store
         * is read on each access, so that a configuration refresh of it is visible.
         *
         * @param inherited The key store to inherit from
         */
        void inheritFrom(KeyStoreConfiguration inherited) {
            this.inherited = inherited;
        }

        private Optional<KeyStoreConfiguration> inherited() {
            return path == null && keyPath == null && certificatePath == null ? Optional.ofNullable(inherited) : Optional.empty();
        }
    }

    /**
     * Configuration properties for SSL trust store.
     */
    public static class TrustStoreConfiguration {
        public static final String PREFIX = "trust-store";
        private @Nullable String path;
        private @Nullable String password;
        private @Nullable String type;
        private @Nullable String provider;
        private @Nullable TrustStoreConfiguration inherited;

        /**
         * The path to the trust store (typically .jks). Can also point to a PEM file containing
         * one or more X.509 certificates. Can use {@code classpath:}, {@code file:},
         * {@code string:} or {@code base64:}.
         *
         * @return The resource containing the trust store
         */
        public Optional<String> getPath() {
            return Optional.ofNullable(path).or(() -> inherited().flatMap(TrustStoreConfiguration::getPath));
        }

        /**
         * @return The password to the keyStore
         */
        public Optional<String> getPassword() {
            return Optional.ofNullable(password).or(() -> inherited().flatMap(TrustStoreConfiguration::getPassword));
        }

        /**
         * @return The key store type
         */
        public Optional<String> getType() {
            return Optional.ofNullable(type).or(() -> inherited().flatMap(TrustStoreConfiguration::getType));
        }

        /**
         * @return Provider for the key store.
         */
        public Optional<String> getProvider() {
            return Optional.ofNullable(provider).or(() -> inherited().flatMap(TrustStoreConfiguration::getProvider));
        }

        /**
         * The path to the trust store (typically .jks). Can also point to a PEM file containing
         * one or more X.509 certificates. Can use {@code classpath:}, {@code file:},
         * {@code string:} or {@code base64:}.
         *
         * @param path The resource containing the trust store
         */
        public void setPath(String path) {
            this.path = path;
        }

        /**
         * Sets the password to use for the keystore.
         *
         * @param password The password
         */
        public void setPassword(String password) {
            this.password = password;
        }

        /**
         * Sets the type of keystore.
         *
         * @param type The keystore type
         */
        public void setType(String type) {
            this.type = type;
        }

        /**
         * Sets the keystore provider name.
         *
         * @param provider The provider
         */
        public void setProvider(String provider) {
            this.provider = provider;
        }

        /**
         * Use the settings of another trust store for what this one does not set, as long as this one sets no path.
         * With a path, nothing is inherited, because the other settings belong to a different file. The other store
         * is read on each access, so that a configuration refresh of it is visible.
         *
         * @param inherited The trust store to inherit from
         */
        void inheritFrom(TrustStoreConfiguration inherited) {
            this.inherited = inherited;
        }

        private Optional<TrustStoreConfiguration> inherited() {
            return path == null ? Optional.ofNullable(inherited) : Optional.empty();
        }
    }
}
