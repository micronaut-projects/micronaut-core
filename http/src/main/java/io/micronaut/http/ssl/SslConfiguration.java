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
import org.jspecify.annotations.Nullable;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.Toggleable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import java.time.Duration;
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

        /**
         * The path to the key store (typically .jks). Can also point to a PEM file containing
         * a private key followed by the X.509 trust chain. Can use {@code classpath:},
         * {@code file:}, {@code string:} or {@code base64:}.
         *
         * @return The resource containing the key store
         */
        public Optional<String> getPath() {
            return Optional.ofNullable(path);
        }

        /**
         * @return The password to the keyStore
         */
        public Optional<String> getPassword() {
            return Optional.ofNullable(password);
        }

        /**
         * @return The key store type
         */
        public Optional<String> getType() {
            return Optional.ofNullable(type);
        }

        /**
         * @return Provider for the key store.
         */
        public Optional<String> getProvider() {
            return Optional.ofNullable(provider);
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
            return keyPath;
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
            return certificatePath;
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

        /**
         * The path to the trust store (typically .jks). Can also point to a PEM file containing
         * one or more X.509 certificates. Can use {@code classpath:}, {@code file:},
         * {@code string:} or {@code base64:}.
         *
         * @return The resource containing the trust store
         */
        public Optional<String> getPath() {
            return Optional.ofNullable(path);
        }

        /**
         * @return The password to the keyStore
         */
        public Optional<String> getPassword() {
            return Optional.ofNullable(password);
        }

        /**
         * @return The key store type
         */
        public Optional<String> getType() {
            return Optional.ofNullable(type);
        }

        /**
         * @return Provider for the key store.
         */
        public Optional<String> getProvider() {
            return Optional.ofNullable(provider);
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
    }

    /**
     * The key store of a configuration block that inherits from the key store of {@code micronaut.ssl}. Without
     * a path in the block, the inherited store stays in use, and the other settings of the block take precedence.
     * With a path, nothing is inherited, because the other settings belong to a different file. This is a view, so
     * that it reflects a configuration refresh of either store.
     */
    static final class InheritingKeyStoreConfiguration extends KeyStoreConfiguration {
        private final KeyStoreConfiguration own;
        private final KeyStoreConfiguration inherited;

        InheritingKeyStoreConfiguration(KeyStoreConfiguration own, KeyStoreConfiguration inherited) {
            this.own = own;
            this.inherited = inherited;
        }

        private boolean hasOwnPath() {
            return own.getPath().isPresent() || own.getKeyPath() != null || own.getCertificatePath() != null;
        }

        @Override
        public Optional<String> getPath() {
            return hasOwnPath() ? own.getPath() : own.getPath().or(inherited::getPath);
        }

        @Override
        public Optional<String> getPassword() {
            return hasOwnPath() ? own.getPassword() : own.getPassword().or(inherited::getPassword);
        }

        @Override
        public Optional<String> getType() {
            return hasOwnPath() ? own.getType() : own.getType().or(inherited::getType);
        }

        @Override
        public Optional<String> getProvider() {
            return hasOwnPath() ? own.getProvider() : own.getProvider().or(inherited::getProvider);
        }

        @Override
        public @Nullable String getKeyPath() {
            return hasOwnPath() ? own.getKeyPath() : inherited.getKeyPath();
        }

        @Override
        public @Nullable String getCertificatePath() {
            return hasOwnPath() ? own.getCertificatePath() : inherited.getCertificatePath();
        }

        @Override
        public void setPath(String path) {
            own.setPath(path);
        }

        @Override
        public void setPassword(String password) {
            own.setPassword(password);
        }

        @Override
        public void setType(String type) {
            own.setType(type);
        }

        @Override
        public void setProvider(String provider) {
            own.setProvider(provider);
        }

        @Override
        public void setKeyPath(@Nullable String keyPath) {
            own.setKeyPath(keyPath);
        }

        @Override
        public void setCertificatePath(@Nullable String certificatePath) {
            own.setCertificatePath(certificatePath);
        }
    }

    /**
     * The trust store of a configuration block that inherits from the trust store of {@code micronaut.ssl}. Without
     * a path in the block, the inherited store stays in use, and the other settings of the block take precedence.
     * With a path, nothing is inherited, because the other settings belong to a different file. This is a view, so
     * that it reflects a configuration refresh of either store.
     */
    static final class InheritingTrustStoreConfiguration extends TrustStoreConfiguration {
        private final TrustStoreConfiguration own;
        private final TrustStoreConfiguration inherited;

        InheritingTrustStoreConfiguration(TrustStoreConfiguration own, TrustStoreConfiguration inherited) {
            this.own = own;
            this.inherited = inherited;
        }

        private boolean hasOwnPath() {
            return own.getPath().isPresent();
        }

        @Override
        public Optional<String> getPath() {
            return hasOwnPath() ? own.getPath() : own.getPath().or(inherited::getPath);
        }

        @Override
        public Optional<String> getPassword() {
            return hasOwnPath() ? own.getPassword() : own.getPassword().or(inherited::getPassword);
        }

        @Override
        public Optional<String> getType() {
            return hasOwnPath() ? own.getType() : own.getType().or(inherited::getType);
        }

        @Override
        public Optional<String> getProvider() {
            return hasOwnPath() ? own.getProvider() : own.getProvider().or(inherited::getProvider);
        }

        @Override
        public void setPath(String path) {
            own.setPath(path);
        }

        @Override
        public void setPassword(String password) {
            own.setPassword(password);
        }

        @Override
        public void setType(String type) {
            own.setType(type);
        }

        @Override
        public void setProvider(String provider) {
            own.setProvider(provider);
        }
    }
}
