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

import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.http.ssl.ClientSslConfiguration;
import io.micronaut.inject.InjectionPoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IsolatedHttpClientConfigurationTest {

    @Test
    void copiesEveryTransportLimit() {
        var source = new DefaultHttpClientConfiguration();
        source.setConnectTimeout(Duration.ofMillis(11));
        source.setConnectTtl(Duration.ofMillis(12));
        source.setConnectionPoolIdleTimeout(Duration.ofMillis(13));
        source.setReadTimeout(Duration.ofMillis(14));
        source.setExpectContinueTimeout(Duration.ofMillis(15));
        source.setReadIdleTimeout(Duration.ofMillis(16));
        source.setRequestTimeout(Duration.ofMillis(17));
        source.setHandshakeTimeout(Duration.ofMillis(18));
        source.setMaxContentLength(1001);
        source.setMaxHeaderSize(1002);
        source.setMaxInitialLineLength(1003);
        source.setMaxChunkSize(1004);
        source.setDecompressionEnabled(false);
        source.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN);
        source.setAddressResolverGroupName("checked");
        source.setEventLoopGroup("isolated");
        source.setLoggerName("application.client");

        var copy = new IsolatedHttpClientConfiguration(source);

        assertEquals(Optional.of(Duration.ofMillis(11)), copy.getConnectTimeout(), "connect timeout");
        assertEquals(Optional.of(Duration.ofMillis(12)), copy.getConnectTtl(), "connect TTL");
        assertEquals(Optional.of(Duration.ofMillis(13)), copy.getConnectionPoolIdleTimeout(), "pool idle timeout");
        assertEquals(Optional.of(Duration.ofMillis(14)), copy.getReadTimeout(), "read timeout");
        assertEquals(Optional.of(Duration.ofMillis(15)), copy.getExpectContinueTimeout(), "expect-continue timeout");
        assertEquals(Optional.of(Duration.ofMillis(16)), copy.getReadIdleTimeout(), "read idle timeout");
        assertEquals(Duration.ofMillis(17), copy.getRequestTimeout(), "request timeout");
        assertEquals(Optional.of(Duration.ofMillis(18)), copy.getHandshakeTimeout(), "handshake timeout");
        assertEquals(1001, copy.getMaxContentLength(), "max content length");
        assertEquals(1002, copy.getMaxHeaderSize(), "max header size");
        assertEquals(1003, copy.getMaxInitialLineLength(), "max initial line length");
        assertEquals(1004, copy.getMaxChunkSize(), "max chunk size");
        assertFalse(copy.isDecompressionEnabled(), "decompression");
        assertEquals(HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN, copy.getDnsResolutionMode(), "DNS resolution mode");
        assertEquals("checked", copy.getAddressResolverGroupName(), "address resolver group");
        assertEquals("isolated", copy.getEventLoopGroup(), "event loop group");
        assertEquals(Optional.of("application.client"), copy.getLoggerName(), "logger name");
    }

    @Test
    void keepsTimeoutsTheSourceLeftUnset() {
        var source = new DefaultHttpClientConfiguration();
        source.setConnectTimeout(null);
        source.setReadTimeout(null);
        source.setExpectContinueTimeout(null);
        source.setReadIdleTimeout(null);

        var copy = new IsolatedHttpClientConfiguration(source);

        assertTrue(copy.getConnectTimeout().isEmpty(), "connect timeout");
        assertTrue(copy.getReadTimeout().isEmpty(), "read timeout");
        assertTrue(copy.getExpectContinueTimeout().isEmpty(), "expect-continue timeout");
        assertTrue(copy.getReadIdleTimeout().isEmpty(), "read idle timeout");
    }

    @Test
    void copiesThePoolSettingsIntoAnIndependentPool() {
        var source = new DefaultHttpClientConfiguration();
        var sourcePool = source.getConnectionPoolConfiguration();
        sourcePool.setEnabled(false);
        sourcePool.setMaxPendingAcquires(7);
        sourcePool.setMaxConcurrentHttp1Connections(3);
        sourcePool.setAcquireTimeout(Duration.ofMillis(19));

        var copy = new IsolatedHttpClientConfiguration(source);
        var pool = copy.getConnectionPoolConfiguration();
        assertSame(pool, copy.getConnectionPoolConfiguration(), "the same pool on every call");
        assertNotSame(sourcePool, pool, "a copy of the pool");
        assertFalse(pool.isEnabled(), "enabled");
        assertEquals(7, pool.getMaxPendingAcquires(), "max pending acquires");
        assertEquals(3, pool.getMaxConcurrentHttp1Connections(), "max HTTP/1 connections");
        assertEquals(Optional.of(Duration.ofMillis(19)), pool.getAcquireTimeout(), "acquire timeout");

        sourcePool.setMaxPendingAcquires(70);
        assertEquals(7, pool.getMaxPendingAcquires(), "later source changes stay out of the copy");
    }

    @Test
    void ignoresRedirectProxyAndSslSettings() {
        var source = new DefaultHttpClientConfiguration();
        source.setFollowRedirects(true);
        source.setProxyType(Proxy.Type.HTTP);
        source.setProxyAddress(new InetSocketAddress("localhost", 1));
        source.setProxySelector(ProxySelector.of(new InetSocketAddress("localhost", 2)));
        var ssl = new ClientSslConfiguration();
        ssl.setInsecureTrustAllCertificates(true);
        ssl.setEndpointIdentification(false);
        ssl.getKeyStore().setPath("classpath:client.p12");
        source.setSslConfiguration(ssl);

        var copy = new IsolatedHttpClientConfiguration(source);

        assertFalse(copy.isFollowRedirects(), "follow redirects");
        assertEquals(Proxy.Type.DIRECT, copy.getProxyType(), "proxy type");
        assertTrue(copy.getProxyAddress().isEmpty(), "proxy address");
        assertTrue(copy.getProxySelector().isEmpty(), "proxy selector");
        var copySsl = (ClientSslConfiguration) copy.getSslConfiguration();
        assertNotSame(ssl, copySsl, "SSL configuration");
        assertFalse(copySsl.isInsecureTrustAllCertificates(), "trust all certificates");
        assertTrue(copySsl.isEndpointIdentification(), "endpoint identification");
        assertTrue(copySsl.getKeyStore().getPath().isEmpty(), "client key store");
    }

    @Test
    void rejectsChangesToTheConnectionSettings() {
        var copy = new IsolatedHttpClientConfiguration(new DefaultHttpClientConfiguration());
        var proxy = new InetSocketAddress("localhost", 1);
        List<Executable> changes = List.of(
            () -> copy.setFollowRedirects(true),
            () -> copy.setFollowAltSvc(true),
            () -> copy.setFollowAltSvcOtherHosts(true),
            () -> copy.setSslConfiguration(new ClientSslConfiguration()),
            () -> copy.setProxySslConfiguration(new ClientSslConfiguration()),
            () -> copy.setProxyType(Proxy.Type.HTTP),
            () -> copy.setProxyAddress(proxy),
            () -> copy.setProxyUsername("user"),
            () -> copy.setProxyPassword("password"),
            () -> copy.setProxySelector(ProxySelector.of(proxy)),
            () -> copy.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.NOOP),
            () -> copy.setAddressResolverGroupName("other")
        );
        for (int i = 0; i < changes.size(); i++) {
            assertThrows(UnsupportedOperationException.class, changes.get(i), "change " + i);
        }
        assertFalse(copy.isFollowRedirects(), "follow redirects");
        assertTrue(copy.getProxyAddress().isEmpty(), "proxy address");
        copy.setLoggerName("other");
        assertEquals(Optional.of("other"), copy.getLoggerName(), "other settings stay writable");
    }

    @Test
    void namesTheIgnoredSettingsThatDifferFromTheDefaults() {
        assertEquals(List.of(), IsolatedHttpClientConfiguration.ignoredSettings(new DefaultHttpClientConfiguration()), "defaults");

        var trustAll = new DefaultHttpClientConfiguration();
        var trustAllSsl = new ClientSslConfiguration();
        trustAllSsl.setInsecureTrustAllCertificates(true);
        trustAll.setSslConfiguration(trustAllSsl);
        assertEquals(List.of("SSL"), IsolatedHttpClientConfiguration.ignoredSettings(trustAll), "trust all");

        var noHostnameCheck = new DefaultHttpClientConfiguration();
        var noHostnameCheckSsl = new ClientSslConfiguration();
        noHostnameCheckSsl.setEndpointIdentification(false);
        noHostnameCheck.setSslConfiguration(noHostnameCheckSsl);
        assertEquals(List.of("SSL"), IsolatedHttpClientConfiguration.ignoredSettings(noHostnameCheck), "no hostname check");

        var keyStore = new DefaultHttpClientConfiguration();
        keyStore.getSslConfiguration().getKeyStore().setPath("classpath:client.p12");
        assertEquals(List.of("SSL"), IsolatedHttpClientConfiguration.ignoredSettings(keyStore), "key store");

        var trustStore = new DefaultHttpClientConfiguration();
        trustStore.getSslConfiguration().getTrustStore().setPath("classpath:trust.p12");
        assertEquals(List.of("SSL"), IsolatedHttpClientConfiguration.ignoredSettings(trustStore), "trust store");

        var proxyType = new DefaultHttpClientConfiguration();
        proxyType.setProxyType(Proxy.Type.HTTP);
        assertEquals(List.of("proxy"), IsolatedHttpClientConfiguration.ignoredSettings(proxyType), "proxy type");

        var proxyAddress = new DefaultHttpClientConfiguration();
        proxyAddress.setProxyAddress(new InetSocketAddress("localhost", 1));
        assertEquals(List.of("proxy"), IsolatedHttpClientConfiguration.ignoredSettings(proxyAddress), "proxy address");

        var proxySelector = new DefaultHttpClientConfiguration();
        proxySelector.setProxySelector(ProxySelector.of(new InetSocketAddress("localhost", 1)));
        trustAll.setProxySelector(ProxySelector.of(new InetSocketAddress("localhost", 1)));
        assertEquals(List.of("proxy"), IsolatedHttpClientConfiguration.ignoredSettings(proxySelector), "proxy selector");
        assertEquals(List.of("SSL", "proxy"), IsolatedHttpClientConfiguration.ignoredSettings(trustAll), "both");
    }

    @Test
    void registriesRejectIsolatedClientsUnlessTheyImplementThem() {
        HttpClientRegistry<HttpClient> registry = new HttpClientRegistry<>() {
            @Override
            public HttpClient getClient(AnnotationMetadata annotationMetadata) {
                throw new UnsupportedOperationException();
            }

            @Override
            public HttpClient getClient(HttpVersionSelection httpVersion, String clientId, String path) {
                throw new UnsupportedOperationException();
            }

            @Override
            public HttpClient resolveClient(InjectionPoint<?> injectionPoint, LoadBalancer loadBalancer,
                                            HttpClientConfiguration configuration, BeanContext beanContext) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void disposeClient(AnnotationMetadata annotationMetadata) {
            }
        };
        var configuration = new DefaultHttpClientConfiguration();

        var e = assertThrows(UnsupportedOperationException.class, () -> registry.createIsolatedClient(configuration));
        assertTrue(e.getMessage().startsWith(registry.getClass().getName() + " does not support isolated clients."), e.getMessage());
    }
}
