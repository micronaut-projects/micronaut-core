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

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SslConfigurationCopyTest {
    /**
     * Getters of the nested key and store configurations, which are compared getter by getter.
     */
    private static final Set<String> NESTED = Set.of("getKey", "getKeyStore", "getTrustStore");

    @Test
    void copiesEveryClientSetting() throws Exception {
        SSLContext context = SSLContext.getDefault();
        HostnameVerifier verifier = (host, session) -> true;
        var source = new ClientSslConfiguration();
        source.setInsecureTrustAllCertificates(true);
        source.setEndpointIdentification(false);
        source.setAllowMissingCloseNotify(true);
        source.setHostnameVerifier(verifier);
        source.setSslContext(context);
        configureCommonSettings(source);

        var copy = assertInstanceOf(ClientSslConfiguration.class, SslConfiguration.copyOf(source));

        assertTrue(copy.isInsecureTrustAllCertificates());
        assertFalse(copy.isEndpointIdentification());
        assertTrue(copy.isAllowMissingCloseNotify());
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

    @Test
    void keepsTheProtocolsThatTheStrictPolicyDerives() {
        var source = new ClientSslConfiguration();
        source.setPqcPolicy(PqcPolicy.STRICT);

        SslConfiguration copy = SslConfiguration.copyOf(source);
        assertArrayEquals(new String[]{"TLSv1.3"}, copy.getProtocols().orElseThrow());

        copy.setPqcPolicy(PqcPolicy.RELAXED);
        assertTrue(copy.getProtocols().isEmpty());
    }

    @Test
    void keepsTheProtocolsOfAnOverriddenGetterUnderTheStrictPolicy() {
        var source = new ClientSslConfiguration() {
            @Override
            public Optional<String[]> getProtocols() {
                return Optional.of(new String[]{"TLSv1.2", "TLSv1.3"});
            }
        };
        source.setPqcPolicy(PqcPolicy.STRICT);

        SslConfiguration copy = SslConfiguration.copyOf(source);

        assertArrayEquals(new String[]{"TLSv1.2", "TLSv1.3"}, copy.getProtocols().orElseThrow());
        copy.setPqcPolicy(PqcPolicy.NONE);
        assertArrayEquals(new String[]{"TLSv1.2", "TLSv1.3"}, copy.getProtocols().orElseThrow());
    }

    @Test
    void keepsExplicitProtocolsUnderTheStrictPolicy() {
        var source = new ClientSslConfiguration();
        source.setPqcPolicy(PqcPolicy.STRICT);
        source.setProtocols(new String[]{"TLSv1.2", "TLSv1.3"});

        SslConfiguration copy = SslConfiguration.copyOf(source);
        copy.setPqcPolicy(PqcPolicy.NONE);

        assertArrayEquals(new String[]{"TLSv1.2", "TLSv1.3"}, copy.getProtocols().orElseThrow());
    }

    @Test
    void readsKeyAndStoresThroughTheirGetters() {
        var key = new SslConfiguration.KeyConfiguration();
        key.setAlias("overridden-alias");
        var keyStore = new SslConfiguration.KeyStoreConfiguration();
        keyStore.setPath("overridden-keystore.p12");
        var trustStore = new SslConfiguration.TrustStoreConfiguration();
        trustStore.setPath("overridden-truststore.p12");
        var source = new ClientSslConfiguration() {
            @Override
            public KeyConfiguration getKey() {
                return key;
            }

            @Override
            public KeyStoreConfiguration getKeyStore() {
                return keyStore;
            }

            @Override
            public TrustStoreConfiguration getTrustStore() {
                return trustStore;
            }
        };

        SslConfiguration copy = SslConfiguration.copyOf(source);

        assertEquals("overridden-alias", copy.getKey().getAlias().orElseThrow());
        assertEquals("overridden-keystore.p12", copy.getKeyStore().getPath().orElseThrow());
        assertEquals("overridden-truststore.p12", copy.getTrustStore().getPath().orElseThrow());
    }

    /**
     * Fails when a TLS setting is added without being configured here and copied by
     * {@link SslConfiguration#copyOf(SslConfiguration)}.
     */
    @Test
    void copiesEverySettingThatHasAGetter() throws Exception {
        var source = new ClientSslConfiguration();
        source.setInsecureTrustAllCertificates(true);
        source.setEndpointIdentification(false);
        source.setAllowMissingCloseNotify(true);
        source.setHostnameVerifier((host, session) -> true);
        source.setSslContext(SSLContext.getDefault());
        configureCommonSettings(source);
        var defaults = new ClientSslConfiguration();

        SslConfiguration copy = SslConfiguration.copyOf(source);

        assertGettersCopied(SslConfiguration.class, defaults, source, copy);
        assertGettersCopied(AbstractClientSslConfiguration.class, defaults, source, copy);
        assertGettersCopied(SslConfiguration.KeyConfiguration.class, defaults.getKey(), source.getKey(), copy.getKey());
        assertGettersCopied(SslConfiguration.KeyStoreConfiguration.class, defaults.getKeyStore(), source.getKeyStore(), copy.getKeyStore());
        assertGettersCopied(SslConfiguration.TrustStoreConfiguration.class, defaults.getTrustStore(), source.getTrustStore(), copy.getTrustStore());
    }

    private static void assertGettersCopied(Class<?> type, Object defaults, Object source, Object copy) throws ReflectiveOperationException {
        for (Method getter : type.getDeclaredMethods()) {
            int modifiers = getter.getModifiers();
            if (!Modifier.isPublic(modifiers) || Modifier.isStatic(modifiers) || getter.getParameterCount() > 0
                || getter.getReturnType() == void.class || NESTED.contains(getter.getName())) {
                continue;
            }
            String name = type.getSimpleName() + "." + getter.getName();
            Object expected = comparable(getter.invoke(source));
            assertNotEquals(comparable(getter.invoke(defaults)), expected, "Set a non-default value for " + name
                + " in configureCommonSettings or copiesEverySettingThatHasAGetter, and copy it in SslConfiguration.copyOf");
            assertEquals(expected, comparable(getter.invoke(copy)), "SslConfiguration.copyOf does not copy " + name);
        }
    }

    private static @Nullable Object comparable(@Nullable Object value) {
        Object unwrapped = value instanceof Optional<?> optional ? optional.orElse(null) : value;
        return unwrapped instanceof Object[] array ? Arrays.asList(array) : unwrapped;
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
