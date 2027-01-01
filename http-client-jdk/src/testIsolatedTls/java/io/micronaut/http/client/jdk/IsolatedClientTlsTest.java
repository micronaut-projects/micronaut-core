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
package io.micronaut.http.client.jdk;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import io.micronaut.context.ApplicationContext;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.exceptions.HttpClientException;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jspecify.annotations.Nullable;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManagerFactory;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs in its own JVM, which the build starts with HTTPS hostname verification of the JDK
 * {@link HttpClient} turned off ({@code jdk.internal.httpclient.disableHostnameVerification}),
 * and which trusts a test authority and offers a client certificate through the
 * {@code javax.net.ssl} key and trust store properties. A plain JDK client then connects to a
 * server whose certificate names another host, and to a server that requires a client
 * certificate: the isolated clients must do neither.
 */
class IsolatedClientTlsTest {
    private static final char[] PASSWORD = "secret".toCharArray();
    private static final String RESPONSE = "fetched";
    private static final AtomicLong SERIAL = new AtomicLong();

    private static KeyStore trustStore;
    private static KeyStore matchingName;
    private static KeyStore otherName;

    private final List<HttpsServer> servers = new ArrayList<>();

    @BeforeAll
    static void trustTheTestAuthorityAndOfferAClientCertificate(@TempDir Path dir) throws Exception {
        KeyPair authority = keyPair();
        X500Name authorityName = new X500Name("CN=Isolated client test authority");
        X509Certificate authorityCertificate = certificate(authorityName, authority, authorityName, authority, null);

        trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("authority", authorityCertificate);
        matchingName = keyStore(authorityName, authority, authorityCertificate, "CN=127.0.0.1", new GeneralName(GeneralName.iPAddress, "127.0.0.1"));
        otherName = keyStore(authorityName, authority, authorityCertificate, "CN=isolated.invalid", new GeneralName(GeneralName.dNSName, "isolated.invalid"));
        KeyStore clientKey = keyStore(authorityName, authority, authorityCertificate, "CN=client", null);

        // read when the first TLS context of the JVM is made, after this method
        System.setProperty("javax.net.ssl.trustStore", write(trustStore, dir.resolve("trust.p12")).toString());
        System.setProperty("javax.net.ssl.trustStorePassword", "secret");
        System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");
        System.setProperty("javax.net.ssl.keyStore", write(clientKey, dir.resolve("client.p12")).toString());
        System.setProperty("javax.net.ssl.keyStorePassword", "secret");
        System.setProperty("javax.net.ssl.keyStoreType", "PKCS12");
    }

    @AfterEach
    void stopServers() {
        servers.forEach(server -> server.stop(0));
    }

    @Test
    void theJdkClientChecksTheHostnameWhenTheJvmDoesNot() throws Exception {
        String url = start(otherName, false);
        assertEquals(RESPONSE, plainJdkClient(url), "the JVM trusts the server and skips the hostname check");

        try (ApplicationContext context = ApplicationContext.run()) {
            var jdk = context.getBean(DefaultJdkHttpClientRegistry.class);
            assertTrue(rejectedCertificate(jdk, url), "the hostname is checked");
            assertEquals(RESPONSE, fetch(jdk, start(matchingName, false)), "a matching hostname is accepted");
        }
    }

    @Test
    void theNettyClientChecksTheHostname() throws Exception {
        String url = start(otherName, false);

        try (ApplicationContext context = ApplicationContext.run()) {
            var netty = context.getBean(HttpClientRegistry.class);
            assertFalse(netty instanceof DefaultJdkHttpClientRegistry, "the Netty registry");
            assertTrue(rejectedCertificate(netty, url), "the hostname is checked");
            assertEquals(RESPONSE, fetch(netty, start(matchingName, false)), "a matching hostname is accepted");
        }
    }

    @Test
    void theClientsSendNoClientCertificate() throws Exception {
        String url = start(matchingName, true);
        assertEquals(RESPONSE, plainJdkClient(url), "the JVM offers its client certificate");

        try (ApplicationContext context = ApplicationContext.run()) {
            var jdk = context.getBean(DefaultJdkHttpClientRegistry.class);
            var netty = context.getBean(HttpClientRegistry.class);
            assertFalse(netty instanceof DefaultJdkHttpClientRegistry, "the Netty registry");
            assertThrows(HttpClientException.class, () -> fetch(jdk, url), "JDK client");
            assertThrows(HttpClientException.class, () -> fetch(netty, url), "Netty client");
        }
    }

    private static String plainJdkClient(String url) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString()).body();
        }
    }

    private static String fetch(HttpClientRegistry<?> registry, String url) throws Exception {
        try (var client = registry.createIsolatedClient(new DefaultHttpClientConfiguration())) {
            return client.toBlocking().retrieve(url);
        }
    }

    private static boolean rejectedCertificate(HttpClientRegistry<?> registry, String url) {
        var e = assertThrows(HttpClientException.class, () -> fetch(registry, url));
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof CertificateException) {
                return true;
            }
        }
        return false;
    }

    private String start(KeyStore serverKey, boolean needClientAuth) throws Exception {
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(serverKey, PASSWORD);
        var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trustStore);
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);

        HttpsServer server = HttpsServer.create(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(sslContext) {
            @Override
            public void configure(HttpsParameters params) {
                SSLParameters parameters = getSSLContext().getDefaultSSLParameters();
                parameters.setNeedClientAuth(needClientAuth);
                params.setSSLParameters(parameters);
            }
        });
        server.createContext("/", exchange -> {
            byte[] body = RESPONSE.getBytes(StandardCharsets.UTF_8);
            try (exchange; OutputStream out = exchange.getResponseBody()) {
                exchange.getResponseHeaders().add("Content-Type", "text/plain");
                exchange.sendResponseHeaders(200, body.length);
                out.write(body);
            }
        });
        server.start();
        servers.add(server);
        return "https://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    private static KeyPair keyPair() throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        return generator.generateKeyPair();
    }

    private static KeyStore keyStore(X500Name issuer, KeyPair issuerKey, X509Certificate issuerCertificate,
                                     String subject, @Nullable GeneralName alternativeName) throws Exception {
        KeyPair key = keyPair();
        X509Certificate certificate = certificate(new X500Name(subject), key, issuer, issuerKey, alternativeName);
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        PrivateKey privateKey = key.getPrivate();
        store.setKeyEntry("key", privateKey, PASSWORD, new Certificate[] {certificate, issuerCertificate});
        return store;
    }

    private static X509Certificate certificate(X500Name subject, KeyPair subjectKey, X500Name issuer, KeyPair issuerKey,
                                               @Nullable GeneralName alternativeName) throws Exception {
        Instant now = Instant.now();
        var builder = new JcaX509v3CertificateBuilder(issuer, BigInteger.valueOf(SERIAL.incrementAndGet()),
            Date.from(now.minus(Duration.ofHours(1))), Date.from(now.plus(Duration.ofDays(1))),
            subject, subjectKey.getPublic());
        boolean authority = subject.equals(issuer);
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(authority));
        if (alternativeName != null) {
            builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(alternativeName));
        }
        var signer = new JcaContentSignerBuilder("SHA256withECDSA").build(issuerKey.getPrivate());
        return new JcaX509CertificateConverter().getCertificate(builder.build(signer));
    }

    private static Path write(KeyStore store, Path file) throws Exception {
        try (OutputStream out = Files.newOutputStream(file)) {
            store.store(out, PASSWORD);
        }
        return file;
    }
}
