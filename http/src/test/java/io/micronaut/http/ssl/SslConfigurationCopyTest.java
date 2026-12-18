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
package io.micronaut.http.ssl;

import org.junit.jupiter.api.Test;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SslConfigurationCopyTest {

    @Test
    void copiesEveryClientSetting() throws Exception {
        SSLContext context = SSLContext.getDefault();
        HostnameVerifier verifier = (host, session) -> true;
        var source = new ClientSslConfiguration();
        source.setInsecureTrustAllCertificates(true);
        source.setEndpointIdentification(false);
        source.setHostnameVerifier(verifier);
        source.setSslContext(context);
        configureCommonSettings(source);

        var copy = assertInstanceOf(ClientSslConfiguration.class, SslConfiguration.copyOf(source));

        assertTrue(copy.isInsecureTrustAllCertificates());
        assertFalse(copy.isEndpointIdentification());
        assertSame(verifier, copy.getHostnameVerifier());
        assertSame(context, copy.getSslContext());
        assertCommonSettingsCopied(source, copy);
    }

    @Test
    void copiesEveryCommonSettingOfAPlainConfiguration() {
        var source = new SslConfiguration();
        configureCommonSettings(source);

        SslConfiguration copy = SslConfiguration.copyOf(source);

        assertEquals(SslConfiguration.class, copy.getClass());
        assertCommonSettingsCopied(source, copy);
    }

    private static void configureCommonSettings(SslConfiguration source) {
        source.setEnabled(false);
        source.setPort(9443);
        source.setBuildSelfSigned(true);
        source.getKey().setPassword("key-password");
        source.getKey().setAlias("key-alias");
        source.getKeyStore().setPath("keystore.p12");
        source.getKeyStore().setKeyPath("key.pem");
        source.getKeyStore().setCertificatePath("cert.pem");
        source.getKeyStore().setPassword("keystore-password");
        source.getKeyStore().setType("PKCS12");
        source.getKeyStore().setProvider("keystore-provider");
        source.getTrustStore().setPath("truststore.p12");
        source.getTrustStore().setPassword("truststore-password");
        source.getTrustStore().setType("JKS");
        source.getTrustStore().setProvider("truststore-provider");
        source.setKeyName("key-name");
        source.setTrustName("trust-name");
        source.setClientAuthentication(ClientAuthentication.NEED);
        source.setCiphers(new String[]{"TLS_AES_128_GCM_SHA256"});
        source.setProtocols(new String[]{"TLSv1.3"});
        source.setKeyExchangeGroups(new String[]{"x25519"});
        source.setPqcPolicy(PqcPolicy.RELAXED);
        source.setProtocol("TLSv1.3");
        source.setHandshakeTimeout(Duration.ofSeconds(3));
        source.setPreferOpenssl(false);
    }

    private static void assertCommonSettingsCopied(SslConfiguration source, SslConfiguration copy) {
        assertFalse(copy.isEnabled());
        assertEquals(9443, copy.getPort());
        assertTrue(copy.buildSelfSigned());
        assertNotSame(source.getKey(), copy.getKey());
        assertEquals("key-password", copy.getKey().getPassword().orElseThrow());
        assertEquals("key-alias", copy.getKey().getAlias().orElseThrow());
        assertNotSame(source.getKeyStore(), copy.getKeyStore());
        assertEquals("keystore.p12", copy.getKeyStore().getPath().orElseThrow());
        assertEquals("key.pem", copy.getKeyStore().getKeyPath());
        assertEquals("cert.pem", copy.getKeyStore().getCertificatePath());
        assertEquals("keystore-password", copy.getKeyStore().getPassword().orElseThrow());
        assertEquals("PKCS12", copy.getKeyStore().getType().orElseThrow());
        assertEquals("keystore-provider", copy.getKeyStore().getProvider().orElseThrow());
        assertNotSame(source.getTrustStore(), copy.getTrustStore());
        assertEquals("truststore.p12", copy.getTrustStore().getPath().orElseThrow());
        assertEquals("truststore-password", copy.getTrustStore().getPassword().orElseThrow());
        assertEquals("JKS", copy.getTrustStore().getType().orElseThrow());
        assertEquals("truststore-provider", copy.getTrustStore().getProvider().orElseThrow());
        assertEquals("key-name", copy.getKeyName());
        assertEquals("trust-name", copy.getTrustName());
        assertEquals(ClientAuthentication.NEED, copy.getClientAuthentication().orElseThrow());
        assertCopiedArray(source.getCiphers().orElseThrow(), copy.getCiphers().orElseThrow());
        assertCopiedArray(source.getProtocols().orElseThrow(), copy.getProtocols().orElseThrow());
        assertCopiedArray(source.getKeyExchangeGroups().orElseThrow(), copy.getKeyExchangeGroups().orElseThrow());
        assertEquals(PqcPolicy.RELAXED, copy.getPqcPolicy());
        assertEquals("TLSv1.3", copy.getProtocol().orElseThrow());
        assertEquals(Duration.ofSeconds(3), copy.getHandshakeTimeout());
        assertFalse(copy.isPreferOpenssl());
    }

    private static void assertCopiedArray(String[] expected, String[] actual) {
        assertArrayEquals(expected, actual);
        assertNotSame(expected, actual);
    }
}
