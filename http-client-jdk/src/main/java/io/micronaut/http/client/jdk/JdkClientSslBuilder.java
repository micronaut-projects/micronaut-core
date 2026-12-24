/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.http.client.jdk;

import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.http.HttpVersion;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.ssl.AbstractClientSslConfiguration;
import io.micronaut.http.ssl.SslBuilder;
import io.micronaut.http.ssl.SslConfiguration;
import io.micronaut.http.ssl.SslConfigurationException;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Objects;
import java.util.Optional;

/**
 * The Javanet implementation of {@link SslBuilder} that generates an {@link SSLContext} to create a client that
 * supports SSL.
 *
 * @author Tim Yates
 * @since 4.0.0
 */
@Singleton
@Internal
@Experimental
@BootstrapContextCompatible
public final class JdkClientSslBuilder extends SslBuilder<SSLContext> {

    private static final Logger LOG = LoggerFactory.getLogger(JdkClientSslBuilder.class);

    /**
     * @param resourceResolver The resource resolver
     */
    public JdkClientSslBuilder(ResourceResolver resourceResolver) {
        super(resourceResolver);
    }

    @Override
    public Optional<SSLContext> build(SslConfiguration ssl) {
        return build(ssl, HttpVersion.HTTP_1_1);
    }

    @Override
    public Optional<SSLContext> build(SslConfiguration ssl, HttpVersion httpVersion) {
        return Optional.ofNullable(build(ssl, HttpVersionSelection.forLegacyVersion(httpVersion)));
    }

    @Nullable
    public SSLContext build(SslConfiguration ssl, HttpVersionSelection versionSelection) {
        if (!ssl.isEnabled()) {
            return null;
        }
        TrustManagerFactory trustManagerFactory = getTrustManagerFactory(ssl);
        KeyManagerFactory keyManagerFactory = Objects.requireNonNull(getKeyManagerFactory(ssl), "KeyManagerFactory cannot be null");
        try {
            SSLContext tls = SSLContext.getInstance(ssl.getProtocol().orElse("TLS"));
            if (trustManagerFactory == null) {
                trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            }
            TrustManager[] trustManagers = trustManagerFactory.getTrustManagers();
            if (ssl instanceof AbstractClientSslConfiguration clientSslConfiguration && clientSslConfiguration.isInsecureTrustAllCertificates()) {
                if (LOG.isWarnEnabled()) {
                    LOG.warn("Trust all certificates is enabled. This is insecure and should not be used in production");
                }
                trustManagers = new TrustManager[] { new TrustAllTrustManager() };
            }
            tls.init(keyManagerFactory.getKeyManagers(), trustManagers, null);
            return tls;
        } catch (NoSuchAlgorithmException | KeyManagementException e) {
            throw new SslConfigurationException("Error initializing SSL context: " + e.getMessage(), e);
        }
    }

    /**
     * Limits the key store to the entry of the configured alias. Otherwise, the JDK picks any key
     * that matches the request of the server.
     */
    @Override
    protected Optional<KeyStore> getKeyStore(SslConfiguration ssl) throws Exception {
        Optional<KeyStore> keyStore = super.getKeyStore(ssl);
        String alias = ssl.getKey().getAlias().orElse(null);
        if (keyStore.isEmpty() || alias == null) {
            return keyStore;
        }
        char[] password = ssl.getKey().getPassword()
            .or(() -> ssl.getKeyStore().getPassword())
            .map(String::toCharArray)
            .orElse(null);
        return Optional.of(selectAlias(keyStore.get(), alias, password));
    }

    private static KeyStore selectAlias(KeyStore keyStore, String alias, char @Nullable [] password) throws GeneralSecurityException, IOException {
        if (!keyStore.containsAlias(alias)) {
            throw new SslConfigurationException("Alias " + alias + " not found in key store");
        }
        if (!(keyStore.getKey(alias, password) instanceof PrivateKey key)) {
            throw new SslConfigurationException("There is no private key associated with the alias " + alias);
        }
        KeyStore selected = KeyStore.getInstance(keyStore.getType(), keyStore.getProvider());
        selected.load(null, null);
        selected.setKeyEntry(alias, key, password, keyStore.getCertificateChain(alias));
        return selected;
    }

    @SuppressWarnings("java:S4830") // This is explicitly to turn security off when isInsecureTrustAllCertificates
    private static final class TrustAllTrustManager implements X509TrustManager {

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            // trust everything
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            // trust everything
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
