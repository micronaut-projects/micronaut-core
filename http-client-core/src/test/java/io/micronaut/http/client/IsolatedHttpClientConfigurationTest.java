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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.http.ssl.ClientSslConfiguration;
import io.micronaut.inject.InjectionPoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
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
        source.setMaxConcurrentRequests(1005);
        source.setDecompressionEnabled(false);
        source.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN);
        source.setAddressResolverGroupName("checked");
        source.setAddressPolicy(HttpClientAddressPolicy.publicAddresses());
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
        assertEquals(1005, copy.getMaxConcurrentRequests(), "max concurrent requests");
        assertNotNull(copy.getConcurrencyLimiter(), "concurrency limiter");
        assertEquals(1005, copy.getConcurrencyLimiter().getMaxConcurrent(), "limit of the limiter");
        assertNotSame(source.getConcurrencyLimiter(), copy.getConcurrencyLimiter(), "permits of its own");
        assertFalse(copy.isDecompressionEnabled(), "decompression");
        assertEquals(HttpClientConfiguration.DnsResolutionMode.ROUND_ROBIN, copy.getDnsResolutionMode(), "DNS resolution mode");
        assertEquals("checked", copy.getAddressResolverGroupName(), "address resolver group");
        assertSame(HttpClientAddressPolicy.publicAddresses(), copy.getAddressPolicy(), "address policy");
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
    void keepsTheDefaultPoolIdleTimeoutOfTheSource() {
        var copy = new IsolatedHttpClientConfiguration(new DefaultHttpClientConfiguration());

        assertEquals(Optional.of(Duration.ofSeconds(60)), copy.getConnectionPoolIdleTimeout(), "pool idle timeout");
    }

    @Test
    void closesIdleConnectionsWhenTheSourceSetsNoPoolIdleTimeout() {
        var source = new DefaultHttpClientConfiguration();
        source.setConnectionPoolIdleTimeout(null);

        var copy = new IsolatedHttpClientConfiguration(source);

        assertEquals(Optional.of(Duration.ofSeconds(30)), copy.getConnectionPoolIdleTimeout(), "pool idle timeout");
    }

    @Test
    void copiesThePoolSettingsIntoAnIndependentPool() {
        var source = new DefaultHttpClientConfiguration();
        var sourcePool = source.getConnectionPoolConfiguration();
        sourcePool.setEnabled(false);
        sourcePool.setMaxPendingAcquires(7);
        sourcePool.setMaxConcurrentHttp1Connections(3);
        sourcePool.setAcquireTimeout(Duration.ofMillis(19));
        sourcePool.setMaxPendingConnections(5);
        sourcePool.setMaxConcurrentRequestsPerHttp2Connection(9);
        sourcePool.setMaxConcurrentHttp2Connections(2);
        sourcePool.setConnectionLocality(HttpClientConfiguration.ConnectionPoolConfiguration.ConnectionLocality.IGNORE);
        sourcePool.setVersion(HttpClientConfiguration.ConnectionPoolConfiguration.PoolVersion.V4_0);

        var copy = new IsolatedHttpClientConfiguration(source);
        var pool = copy.getConnectionPoolConfiguration();
        assertSame(pool, copy.getConnectionPoolConfiguration(), "the same pool on every call");
        assertNotSame(sourcePool, pool, "a copy of the pool");
        assertFalse(pool.isEnabled(), "enabled");
        assertEquals(7, pool.getMaxPendingAcquires(), "max pending acquires");
        assertEquals(3, pool.getMaxConcurrentHttp1Connections(), "max HTTP/1 connections");
        assertEquals(Optional.of(Duration.ofMillis(19)), pool.getAcquireTimeout(), "acquire timeout");
        assertEquals(5, pool.getMaxPendingConnections(), "max pending connections");
        assertEquals(9, pool.getMaxConcurrentRequestsPerHttp2Connection(), "max requests per HTTP/2 connection");
        assertEquals(2, pool.getMaxConcurrentHttp2Connections(), "max HTTP/2 connections");
        assertEquals(HttpClientConfiguration.ConnectionPoolConfiguration.ConnectionLocality.IGNORE, pool.getConnectionLocality(), "connection locality");
        assertEquals(HttpClientConfiguration.ConnectionPoolConfiguration.PoolVersion.V4_9, pool.getVersion(), "the pool that retires the pools of unused origins");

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

    static Stream<Arguments> setters() {
        return Arrays.stream(HttpClientConfiguration.class.getMethods())
            .filter(m -> m.getName().startsWith("set") && m.getParameterCount() == 1 && !Modifier.isStatic(m.getModifiers()))
            .filter(m -> !m.getName().equals("setLoggerName"))
            .sorted(Comparator.comparing(Method::getName))
            .map(m -> Arguments.of(m.getName(), m));
    }

    /**
     * Every setter, those added to {@link HttpClientConfiguration} later included, is frozen: a
     * setter that the isolated configuration does not override fails here with something other
     * than {@link UnsupportedOperationException}, or with nothing at all.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("setters")
    void rejectsChangesToEverySetting(String name, Method setter) {
        var copy = new IsolatedHttpClientConfiguration(new DefaultHttpClientConfiguration());
        Class<?> type = setter.getParameterTypes()[0];
        Object value = type == boolean.class ? Boolean.TRUE : type == int.class ? Integer.valueOf(1) : null;

        var e = assertThrows(InvocationTargetException.class, () -> setter.invoke(copy, value), name);
        assertInstanceOf(UnsupportedOperationException.class, e.getCause(), name);
    }

    static Stream<Arguments> poolSetters() {
        return Arrays.stream(HttpClientConfiguration.ConnectionPoolConfiguration.class.getMethods())
            .filter(m -> m.getName().startsWith("set") && m.getParameterCount() == 1 && !Modifier.isStatic(m.getModifiers()))
            .sorted(Comparator.comparing(Method::getName))
            .map(m -> Arguments.of(m.getName(), m));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("poolSetters")
    void rejectsChangesToEveryPoolSetting(String name, Method setter) {
        var pool = new IsolatedHttpClientConfiguration(new DefaultHttpClientConfiguration()).getConnectionPoolConfiguration();
        Class<?> type = setter.getParameterTypes()[0];
        Object value = type == boolean.class ? Boolean.FALSE : type == int.class ? Integer.valueOf(1) : null;

        var e = assertThrows(InvocationTargetException.class, () -> setter.invoke(pool, value), name);
        assertInstanceOf(UnsupportedOperationException.class, e.getCause(), name);
    }

    @Test
    void keepsTheSettingsAfterARejectedChange() {
        var copy = new IsolatedHttpClientConfiguration(new DefaultHttpClientConfiguration());
        var proxy = new InetSocketAddress("localhost", 1);

        assertThrows(UnsupportedOperationException.class, () -> copy.setFollowRedirects(true), "follow redirects");
        assertThrows(UnsupportedOperationException.class, () -> copy.setProxyAddress(proxy), "proxy address");
        assertThrows(UnsupportedOperationException.class, () -> copy.setDnsResolutionMode(HttpClientConfiguration.DnsResolutionMode.NOOP), "DNS resolution mode");
        assertThrows(UnsupportedOperationException.class, () -> copy.setAddressResolverGroupName("other"), "address resolver group");
        assertThrows(UnsupportedOperationException.class, () -> copy.setMaxRedirects(50), "max redirects");

        assertFalse(copy.isFollowRedirects(), "follow redirects");
        assertTrue(copy.getProxyAddress().isEmpty(), "proxy address");
        assertEquals(HttpClientConfiguration.DnsResolutionMode.DEFAULT, copy.getDnsResolutionMode(), "DNS resolution mode");
        assertNull(copy.getAddressResolverGroupName(), "address resolver group");
        assertEquals(new DefaultHttpClientConfiguration().getMaxRedirects(), copy.getMaxRedirects(), "max redirects");

        copy.setLoggerName("other");
        assertEquals(Optional.of("other"), copy.getLoggerName(), "the Netty client builder sets the logger name");
    }

    @Test
    void changingTheReturnedSslConfigurationHasNoEffect() {
        var copy = new IsolatedHttpClientConfiguration(new DefaultHttpClientConfiguration());
        var ssl = (ClientSslConfiguration) copy.getSslConfiguration();
        ssl.setInsecureTrustAllCertificates(true);
        ssl.setEndpointIdentification(false);
        ssl.getKeyStore().setPath("classpath:client.p12");
        ssl.getTrustStore().setPath("classpath:trust.p12");

        var current = (ClientSslConfiguration) copy.getSslConfiguration();
        assertNotSame(ssl, current, "a new SSL configuration on every call");
        assertTrue(current.isEnabled(), "enabled");
        assertFalse(current.isInsecureTrustAllCertificates(), "trust all certificates");
        assertTrue(current.isEndpointIdentification(), "endpoint identification");
        assertTrue(current.getKeyStore().getPath().isEmpty(), "client key store");
        assertTrue(current.getTrustStore().getPath().isEmpty(), "trust store");
        assertTrue(copy.getProxySslConfiguration().isEmpty(), "no proxy SSL configuration");
    }

    @Test
    void returnsReadOnlyCollections() {
        var copy = new IsolatedHttpClientConfiguration(new DefaultHttpClientConfiguration());
        List<Consumer<IsolatedHttpClientConfiguration>> changes = List.of(
            c -> c.getRedirectAlwaysFilteredHeaders().clear(),
            c -> c.getRedirectAdditionalNonPreserveBodyFilteredHeaders().clear(),
            c -> c.getRedirectCrossOriginFilteredHeaders().clear(),
            c -> c.getAlpnModes().set(0, "h3"),
            c -> c.getChannelOptions().put("SO_KEEPALIVE", true)
        );
        for (int i = 0; i < changes.size(); i++) {
            Consumer<IsolatedHttpClientConfiguration> change = changes.get(i);
            assertThrows(UnsupportedOperationException.class, () -> change.accept(copy), "collection " + i);
        }
        var defaults = new DefaultHttpClientConfiguration();
        assertEquals(defaults.getRedirectAlwaysFilteredHeaders(), copy.getRedirectAlwaysFilteredHeaders(), "always filtered headers");
        assertEquals(defaults.getRedirectAdditionalNonPreserveBodyFilteredHeaders(), copy.getRedirectAdditionalNonPreserveBodyFilteredHeaders(), "non-preserve-body filtered headers");
        assertEquals(defaults.getRedirectCrossOriginFilteredHeaders(), copy.getRedirectCrossOriginFilteredHeaders(), "cross-origin filtered headers");
        assertEquals(defaults.getAlpnModes(), copy.getAlpnModes(), "ALPN modes");
        assertTrue(copy.getChannelOptions().isEmpty(), "channel options");
    }

    static Stream<Arguments> ignoredSettings() {
        return Stream.of(
            Arguments.of("defaults", (Consumer<DefaultHttpClientConfiguration>) c -> { }, List.of()),
            Arguments.of("trust all", (Consumer<DefaultHttpClientConfiguration>) c -> trustAll(c), List.of("SSL")),
            Arguments.of("no hostname check", (Consumer<DefaultHttpClientConfiguration>) c -> {
                var ssl = new ClientSslConfiguration();
                ssl.setEndpointIdentification(false);
                c.setSslConfiguration(ssl);
            }, List.of("SSL")),
            Arguments.of("key store", (Consumer<DefaultHttpClientConfiguration>) c -> c.getSslConfiguration().getKeyStore().setPath("classpath:client.p12"), List.of("SSL")),
            Arguments.of("trust store", (Consumer<DefaultHttpClientConfiguration>) c -> c.getSslConfiguration().getTrustStore().setPath("classpath:trust.p12"), List.of("SSL")),
            Arguments.of("proxy type", (Consumer<DefaultHttpClientConfiguration>) c -> c.setProxyType(Proxy.Type.HTTP), List.of("proxy")),
            Arguments.of("proxy address", (Consumer<DefaultHttpClientConfiguration>) c -> c.setProxyAddress(new InetSocketAddress("localhost", 1)), List.of("proxy")),
            Arguments.of("proxy selector", (Consumer<DefaultHttpClientConfiguration>) c -> c.setProxySelector(ProxySelector.of(new InetSocketAddress("localhost", 1))), List.of("proxy")),
            Arguments.of("SSL and proxy", (Consumer<DefaultHttpClientConfiguration>) c -> {
                trustAll(c);
                c.setProxyType(Proxy.Type.SOCKS);
            }, List.of("SSL", "proxy"))
        );
    }

    private static void trustAll(DefaultHttpClientConfiguration configuration) {
        var ssl = new ClientSslConfiguration();
        ssl.setInsecureTrustAllCertificates(true);
        configuration.setSslConfiguration(ssl);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("ignoredSettings")
    void namesTheIgnoredSettingsThatDifferFromTheDefaults(String name, Consumer<DefaultHttpClientConfiguration> change, List<String> expected) {
        var source = new DefaultHttpClientConfiguration();
        change.accept(source);

        assertEquals(expected, IsolatedHttpClientConfiguration.ignoredSettings(source), name);
    }

    @Test
    void warnsAboutTheProxiesItDoesNotUse() {
        var noProxy = new DefaultHttpClientConfiguration();
        assertNull(IsolatedHttpClientConfiguration.proxyWarning(noProxy, new Properties()), "no proxy");
        assertNull(IsolatedHttpClientConfiguration.proxyWarning(noProxy, properties("java.net.useSystemProxies", "false")), "system proxies off");

        var configured = new DefaultHttpClientConfiguration();
        configured.setProxyType(Proxy.Type.HTTP);
        String fromConfiguration = IsolatedHttpClientConfiguration.proxyWarning(configured, new Properties());
        assertEquals("The isolated HTTP client connects directly, without the proxy settings of the supplied configuration"
            + ": a proxy that filters outbound requests does not see its requests", fromConfiguration);

        String fromJvm = IsolatedHttpClientConfiguration.proxyWarning(noProxy, properties("https.proxyHost", "proxy.example"));
        assertNotNull(fromJvm, "JVM proxy");
        assertTrue(fromJvm.contains("without the JVM proxy properties (https.proxyHost)"), fromJvm);

        String both = IsolatedHttpClientConfiguration.proxyWarning(configured, properties("java.net.useSystemProxies", "true"));
        assertNotNull(both, "both");
        assertTrue(both.contains("supplied configuration or the JVM proxy properties (java.net.useSystemProxies)"), both);
    }

    @Test
    void logsTheIgnoredSslSettingsAtDebugLevel() {
        var logger = (Logger) LoggerFactory.getLogger(IsolatedHttpClientConfiguration.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        Level level = logger.getLevel();
        logger.addAppender(appender);
        try {
            var source = new DefaultHttpClientConfiguration();
            trustAll(source);

            new IsolatedHttpClientConfiguration(source);
            assertEquals(List.of(), sslEvents(appender), "nothing at the default level");

            logger.setLevel(Level.DEBUG);
            new IsolatedHttpClientConfiguration(new DefaultHttpClientConfiguration());
            assertEquals(List.of(), sslEvents(appender), "nothing when no SSL setting is ignored");

            new IsolatedHttpClientConfiguration(source);
            List<ILoggingEvent> events = sslEvents(appender);
            assertEquals(1, events.size(), "SSL messages: " + events);
            assertEquals(Level.DEBUG, events.get(0).getLevel(), "level");
        } finally {
            logger.setLevel(level);
            logger.detachAppender(appender);
        }
    }

    /**
     * The same logger warns about the proxy of a JVM that has one: leave that out.
     */
    private static List<ILoggingEvent> sslEvents(ListAppender<ILoggingEvent> appender) {
        return appender.list.stream()
            .filter(e -> e.getFormattedMessage().equals("The isolated HTTP client ignores the SSL settings of the supplied configuration"))
            .toList();
    }

    private static Properties properties(String name, String value) {
        var properties = new Properties();
        properties.setProperty(name, value);
        return properties;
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

    @Test
    void factoriesRejectIsolatedClientsUnlessTheyImplementThem() {
        HttpClientFactory factory = new HttpClientFactory() {
            @Override
            public HttpClient createClient(java.net.URL url) {
                throw new UnsupportedOperationException();
            }

            @Override
            public HttpClient createClient(java.net.URL url, HttpClientConfiguration configuration) {
                throw new UnsupportedOperationException();
            }
        };
        var configuration = new DefaultHttpClientConfiguration();

        var e = assertThrows(UnsupportedOperationException.class, () -> factory.createIsolatedClient(configuration));
        assertTrue(e.getMessage().startsWith(factory.getClass().getName() + " does not support isolated clients."), e.getMessage());
    }
}
