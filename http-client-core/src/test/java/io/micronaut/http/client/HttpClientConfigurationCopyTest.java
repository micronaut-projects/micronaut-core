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

import io.micronaut.http.HttpVersion;
import io.micronaut.http.ssl.ClientSslConfiguration;
import io.micronaut.http.ssl.SslConfiguration;
import io.micronaut.logging.LogLevel;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ThreadFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpClientConfigurationCopyTest {
    /**
     * Credentials are copied from the explicit fields only, and the nested configurations are copied by type and
     * checked by the other tests.
     */
    private static final Set<String> NOT_COPIED_THROUGH_GETTER = Set.of(
        "getProxyUsername",
        "getProxyPassword",
        "getSslConfiguration",
        "getProxySslConfiguration",
        "getConnectionPoolConfiguration",
        "getHttp2Configuration",
        "getWebSocketCompressionConfiguration",
        // counts the requests in flight, see theCopyCountsItsConcurrentRequestsSeparately
        "getConcurrencyLimiter"
    );

    /**
     * Fields that hold the state of the concurrency limiter, not a setting.
     */
    private static final Set<String> NOT_SETTINGS = Set.of("concurrencyLimitLock", "concurrencyLimitUsed");

    @Test
    void copyingDoesNotResolveProxyCredentials() {
        var original = new DefaultHttpClientConfiguration() {
            @Override
            public Optional<String> getProxyUsername() {
                throw new AssertionError("Unexpected proxy username lookup");
            }

            @Override
            public Optional<String> getProxyPassword() {
                throw new AssertionError("Unexpected proxy password lookup");
            }
        };
        original.setProxyUsername("test-user");
        original.setProxyPassword("test-password");
        var copy = original.copy();
        assertEquals("test-user", copy.getProxyUsername().orElseThrow());
        assertEquals("test-password", copy.getProxyPassword().orElseThrow());
    }

    @Test
    void copiesValuesSuppliedByOverrides() throws Exception {
        SSLContext context = SSLContext.getDefault();
        var original = new DefaultHttpClientConfiguration() {
            @Override
            public Optional<Duration> getConnectTimeout() {
                return Optional.of(Duration.ofSeconds(2));
            }
        };
        original.setSslConfiguration(new ClientSslConfiguration() {
            @Override
            public SSLContext getSslContext() {
                return context;
            }
        });
        var copy = original.copy();
        assertEquals(Duration.ofSeconds(2), copy.getConnectTimeout().orElseThrow());
        assertSame(context, copy.getSslConfiguration().getSslContext());
    }

    @Test
    @SuppressWarnings("deprecation")
    void copiesSettingsThatOverridesHide() {
        var original = new DefaultHttpClientConfiguration() {
            @Override
            public OptionalInt getNumOfThreads() {
                return OptionalInt.empty();
            }

            @Override
            public Optional<Class<? extends ThreadFactory>> getThreadFactory() {
                return Optional.empty();
            }

            @Override
            public Optional<SocketAddress> getProxyAddress() {
                return Optional.empty();
            }

            @Override
            public Optional<ProxySelector> getProxySelector() {
                return Optional.empty();
            }

            @Override
            public Optional<SslConfiguration> getProxySslConfiguration() {
                return Optional.empty();
            }

            @Override
            public HttpVersion getHttpVersion() {
                return null;
            }

            @Override
            public String getPcapLoggingPathPattern() {
                return null;
            }
        };
        original.setNumOfThreads(4);
        original.setThreadFactory(TestThreadFactory.class);
        original.setProxyAddress(InetSocketAddress.createUnresolved("proxy.example", 8080));
        original.setProxySelector(ProxySelector.getDefault());
        original.setProxySslConfiguration(new SslConfiguration());
        original.setHttpVersion(HttpVersion.HTTP_2_0);
        original.setPcapLoggingPathPattern("capture.pcap");

        var copy = original.copy();
        assertTrue(copy.getNumOfThreads().isEmpty());
        assertTrue(copy.getThreadFactory().isEmpty());
        assertTrue(copy.getProxyAddress().isEmpty());
        assertTrue(copy.getProxySelector().isEmpty());
        assertTrue(copy.getProxySslConfiguration().isEmpty());
        assertNull(copy.getHttpVersion());
        assertNull(copy.getPcapLoggingPathPattern());

        copy.setHttpVersion(HttpVersion.HTTP_1_1);
        copy.setHttpVersion(null);
        assertEquals(HttpVersion.HTTP_1_1, copy.getHttpVersion());
    }

    @Test
    @SuppressWarnings("deprecation")
    void copiesTheLegacyHttpVersion() {
        var original = new DefaultHttpClientConfiguration();
        original.setHttpVersion(HttpVersion.HTTP_2_0);
        assertEquals(HttpVersion.HTTP_2_0, original.copy().getHttpVersion());
    }

    /**
     * Every common getter is overridden with a non-default value, so the copy only matches when it reads each
     * setting through its getter into the right setter. A getter added to {@link HttpClientConfiguration} fails
     * this test until it is overridden here and copied by {@link HttpClientConfigurationCopy}, or excluded.
     */
    @Test
    @SuppressWarnings("deprecation")
    void copiesEveryCommonSettingThroughItsGetter() throws ReflectiveOperationException {
        SocketAddress proxyAddress = InetSocketAddress.createUnresolved("proxy.example", 8080);
        ProxySelector proxySelector = ProxySelector.of(null);
        var original = new DefaultHttpClientConfiguration() {
            @Override
            public HttpVersion getHttpVersion() {
                return HttpVersion.HTTP_2_0;
            }

            @Override
            public Optional<LogLevel> getLogLevel() {
                return Optional.of(LogLevel.TRACE);
            }

            @Override
            public String getEventLoopGroup() {
                return "copied-loop";
            }

            @Override
            public boolean isBufferErrorBodyForStreaming() {
                return !DEFAULT_BUFFER_ERROR_BODY_FOR_STREAMING;
            }

            @Override
            public boolean isFollowRedirects() {
                return !DEFAULT_FOLLOW_REDIRECTS;
            }

            @Override
            public boolean isExceptionOnErrorStatus() {
                return !DEFAULT_EXCEPTION_ON_ERROR_STATUS;
            }

            @Override
            public boolean isDecompressionEnabled() {
                return false;
            }

            @Override
            public boolean isFollowAltSvc() {
                return !DEFAULT_FOLLOW_ALT_SVC;
            }

            @Override
            public boolean isFollowAltSvcOtherHosts() {
                return !DEFAULT_FOLLOW_ALT_SVC_OTHER_HOSTS;
            }

            @Override
            public Optional<String> getLoggerName() {
                return Optional.of("copied-logger");
            }

            @Override
            public Set<String> getRedirectAlwaysFilteredHeaders() {
                return Set.of("X-Always");
            }

            @Override
            public Set<String> getRedirectAdditionalNonPreserveBodyFilteredHeaders() {
                return Set.of("X-Body");
            }

            @Override
            public Set<String> getRedirectCrossOriginFilteredHeaders() {
                return Set.of("X-Cross-Origin");
            }

            @Override
            public int getMaxRedirects() {
                return 11;
            }

            @Override
            public Charset getDefaultCharset() {
                return StandardCharsets.ISO_8859_1;
            }

            @Override
            public Map<String, Object> getChannelOptions() {
                return Map.of("SO_KEEPALIVE", true);
            }

            @Override
            public Optional<Duration> getReadTimeout() {
                return Optional.of(Duration.ofSeconds(1));
            }

            @Override
            public Optional<Duration> getExpectContinueTimeout() {
                return Optional.of(Duration.ofSeconds(2));
            }

            @Override
            public Duration getRequestTimeout() {
                return Duration.ofSeconds(3);
            }

            @Override
            public Optional<Duration> getReadIdleTimeout() {
                return Optional.of(Duration.ofSeconds(4));
            }

            @Override
            public Optional<Duration> getConnectionPoolIdleTimeout() {
                return Optional.of(Duration.ofSeconds(5));
            }

            @Override
            public Optional<Duration> getConnectTimeout() {
                return Optional.of(Duration.ofSeconds(6));
            }

            @Override
            public Optional<Duration> getConnectTtl() {
                return Optional.of(Duration.ofSeconds(7));
            }

            @Override
            public Optional<Duration> getShutdownQuietPeriod() {
                return Optional.of(Duration.ofSeconds(8));
            }

            @Override
            public Optional<Duration> getShutdownTimeout() {
                return Optional.of(Duration.ofSeconds(9));
            }

            @Override
            public Optional<Duration> getHandshakeTimeout() {
                return Optional.of(Duration.ofSeconds(10));
            }

            @Override
            public OptionalInt getNumOfThreads() {
                return OptionalInt.of(3);
            }

            @Override
            public Optional<Class<? extends ThreadFactory>> getThreadFactory() {
                return Optional.of(TestThreadFactory.class);
            }

            @Override
            public int getMaxContentLength() {
                return 12;
            }

            @Override
            public int getMaxHeaderSize() {
                return 13;
            }

            @Override
            public int getMaxInitialLineLength() {
                return 14;
            }

            @Override
            public int getMaxConcurrentRequests() {
                return 1005;
            }

            @Override
            public int getMaxChunkSize() {
                return 15;
            }

            @Override
            public HttpClientAddressPolicy getAddressPolicy() {
                return HttpClientAddressPolicy.publicAddresses();
            }

            @Override
            public Proxy.Type getProxyType() {
                return Proxy.Type.HTTP;
            }

            @Override
            public HttpProxyMode getProxyMode() {
                return HttpProxyMode.FORWARD;
            }

            @Override
            public Optional<SocketAddress> getProxyAddress() {
                return Optional.of(proxyAddress);
            }

            @Override
            public Optional<ProxySelector> getProxySelector() {
                return Optional.of(proxySelector);
            }

            @Override
            public HttpVersionSelection.PlaintextMode getPlaintextMode() {
                return HttpVersionSelection.PlaintextMode.H2C;
            }

            @Override
            public List<String> getAlpnModes() {
                return List.of(HttpVersionSelection.ALPN_HTTP_1);
            }

            @Override
            public boolean isAllowBlockEventLoop() {
                return !DEFAULT_ALLOW_BLOCK_EVENT_LOOP;
            }

            @Override
            public boolean isBlockingCallerStackTrace() {
                return !DEFAULT_BLOCKING_CALLER_STACK_TRACE;
            }

            @Override
            public DnsResolutionMode getDnsResolutionMode() {
                return DnsResolutionMode.NOOP;
            }

            @Override
            public String getAddressResolverGroupName() {
                return "copied-resolver";
            }

            @Override
            public String getPcapLoggingPathPattern() {
                return "copied.pcap";
            }
        };
        var copy = original.copy();
        assertSame(proxySelector, copy.getProxySelector().orElseThrow());

        Set<String> overridden = new TreeSet<>();
        for (Method method : original.getClass().getDeclaredMethods()) {
            overridden.add(method.getName());
        }
        Set<String> notOverridden = new TreeSet<>();
        for (Method getter : HttpClientConfiguration.class.getDeclaredMethods()) {
            String name = getter.getName();
            boolean isGetter = (name.startsWith("get") || name.startsWith("is")) && getter.getParameterCount() == 0
                && Modifier.isPublic(getter.getModifiers()) && !Modifier.isStatic(getter.getModifiers());
            if (!isGetter || NOT_COPIED_THROUGH_GETTER.contains(name)) {
                continue;
            }
            if (!overridden.contains(name)) {
                notOverridden.add(name);
                continue;
            }
            Object expected = getter.invoke(original);
            assertNotEquals(getter.invoke(new DefaultHttpClientConfiguration()), expected,
                "Return a non-default value from " + name + " in the fixture of copiesEveryCommonSettingThroughItsGetter");
            assertEquals(expected, getter.invoke(copy), "HttpClientConfigurationCopy does not copy " + name + " through its getter");
        }
        assertEquals(Set.of(), notOverridden, "New HttpClientConfiguration getters: " + notOverridden
            + ". Copy each one in HttpClientConfigurationCopy and override it in the fixture of"
            + " copiesEveryCommonSettingThroughItsGetter, or, if it must not be copied through its getter, add it to"
            + " NOT_COPIED_THROUGH_GETTER and copy it another way.");
    }

    /**
     * Fails when a pool, HTTP/2 or WebSocket compression setting is added without being overridden here and
     * copied through its getter.
     */
    @Test
    @SuppressWarnings("deprecation")
    void copiesEveryNestedSettingThroughItsGetter() throws ReflectiveOperationException {
        var pool = new HttpClientConfiguration.ConnectionPoolConfiguration() {
            @Override
            public boolean isEnabled() {
                return !DEFAULT_ENABLED;
            }

            @Override
            public int getMaxPendingAcquires() {
                return 21;
            }

            @Override
            public Optional<Duration> getAcquireTimeout() {
                return Optional.of(Duration.ofSeconds(22));
            }

            @Override
            public int getMaxPendingConnections() {
                return 23;
            }

            @Override
            public int getMaxConcurrentRequestsPerHttp2Connection() {
                return 24;
            }

            @Override
            public int getMaxConcurrentHttp1Connections() {
                return 25;
            }

            @Override
            public int getMaxConcurrentHttp2Connections() {
                return 26;
            }

            @Override
            public ConnectionLocality getConnectionLocality() {
                return ConnectionLocality.ENFORCED_ALWAYS;
            }

            @Override
            public PoolVersion getVersion() {
                return PoolVersion.V4_0;
            }
        };
        var http2 = new HttpClientConfiguration.Http2ClientConfiguration() {
            @Override
            public Duration getPingIntervalRead() {
                return Duration.ofSeconds(31);
            }

            @Override
            public Duration getPingIntervalWrite() {
                return Duration.ofSeconds(32);
            }

            @Override
            public Duration getPingIntervalIdle() {
                return Duration.ofSeconds(33);
            }

            @Override
            public int getMaxHeaderListSize() {
                return 34;
            }

            @Override
            public Integer getInitialWindowSize() {
                return 35;
            }

            @Override
            public Integer getInitialConnectionWindowSize() {
                return 36;
            }
        };
        var compression = new HttpClientConfiguration.WebSocketCompressionConfiguration() {
            @Override
            public boolean isEnabled() {
                return !DEFAULT_ENABLED;
            }
        };
        var original = new DefaultHttpClientConfiguration() {
            @Override
            public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
                return pool;
            }

            @Override
            public Http2ClientConfiguration getHttp2Configuration() {
                return http2;
            }

            @Override
            public WebSocketCompressionConfiguration getWebSocketCompressionConfiguration() {
                return compression;
            }
        };
        var defaults = new DefaultHttpClientConfiguration();

        var copy = original.copy();

        assertNestedGettersCopied(HttpClientConfiguration.ConnectionPoolConfiguration.class, pool,
            defaults.getConnectionPoolConfiguration(), copy.getConnectionPoolConfiguration());
        assertNestedGettersCopied(HttpClientConfiguration.Http2ClientConfiguration.class, http2,
            defaults.getHttp2Configuration(), copy.getHttp2Configuration());
        assertNestedGettersCopied(HttpClientConfiguration.WebSocketCompressionConfiguration.class, compression,
            defaults.getWebSocketCompressionConfiguration(), copy.getWebSocketCompressionConfiguration());
    }

    private static void assertNestedGettersCopied(Class<?> type, Object source, Object defaults, Object copy) throws ReflectiveOperationException {
        Set<String> overridden = new TreeSet<>();
        for (Method method : source.getClass().getDeclaredMethods()) {
            overridden.add(method.getName());
        }
        for (Method getter : type.getDeclaredMethods()) {
            int modifiers = getter.getModifiers();
            if (!Modifier.isPublic(modifiers) || Modifier.isStatic(modifiers) || getter.getParameterCount() > 0
                || getter.getReturnType() == void.class) {
                continue;
            }
            String name = type.getSimpleName() + "." + getter.getName();
            assertTrue(overridden.contains(getter.getName()), "New getter " + name + ": copy it through its getter in the"
                + " copy constructor of " + type.getSimpleName() + " and override it in the fixture of copiesEveryNestedSettingThroughItsGetter");
            Object expected = getter.invoke(source);
            assertNotEquals(getter.invoke(defaults), expected,
                "Return a non-default value from " + name + " in the fixture of copiesEveryNestedSettingThroughItsGetter");
            assertEquals(expected, getter.invoke(copy), "The copy constructor of " + type.getSimpleName() + " does not copy " + name);
        }
    }

    @Test
    void changingTheCopyLeavesTheDefaultsIntact() {
        var original = new DefaultHttpClientConfiguration();
        original.setFollowRedirects(true);
        original.setReadTimeout(Duration.ofSeconds(2));
        original.setChannelOptions(Map.of("TCP_NODELAY", true));
        original.setAlpnModes(List.of("h2", "http/1.1"));
        original.getConnectionPoolConfiguration().setEnabled(true);
        original.getConnectionPoolConfiguration().setMaxPendingAcquires(5);
        original.getHttp2Configuration().setMaxHeaderListSize(1234);
        original.getWebSocketCompressionConfiguration().setEnabled(false);

        var copy = original.copy();
        assertEquals(original.getReadTimeout(), copy.getReadTimeout());
        assertEquals(5, copy.getConnectionPoolConfiguration().getMaxPendingAcquires());
        assertEquals(1234, copy.getHttp2Configuration().getMaxHeaderListSize());
        assertFalse(copy.getWebSocketCompressionConfiguration().isEnabled());

        copy.setFollowRedirects(false);
        copy.getConnectionPoolConfiguration().setEnabled(false);
        copy.getHttp2Configuration().setMaxHeaderListSize(4321);
        copy.getWebSocketCompressionConfiguration().setEnabled(true);
        copy.getChannelOptions().clear();
        copy.getAlpnModes().clear();

        assertNotSame(original.getConnectionPoolConfiguration(), copy.getConnectionPoolConfiguration());
        assertNotSame(original.getHttp2Configuration(), copy.getHttp2Configuration());
        assertNotSame(original.getWebSocketCompressionConfiguration(), copy.getWebSocketCompressionConfiguration());
        assertTrue(original.isFollowRedirects());
        assertTrue(original.getConnectionPoolConfiguration().isEnabled());
        assertEquals(1234, original.getHttp2Configuration().getMaxHeaderListSize());
        assertFalse(original.getWebSocketCompressionConfiguration().isEnabled());
        assertEquals(Map.of("TCP_NODELAY", true), original.getChannelOptions());
        assertEquals(List.of("h2", "http/1.1"), original.getAlpnModes());
    }

    @Test
    void copiesAbsentNestedConfigurations() {
        var original = new DefaultHttpClientConfiguration() {
            @Override
            public Http2ClientConfiguration getHttp2Configuration() {
                return null;
            }

            @Override
            public WebSocketCompressionConfiguration getWebSocketCompressionConfiguration() {
                return null;
            }
        };

        var copy = original.copy();

        assertNull(copy.getHttp2Configuration());
        assertNull(copy.getWebSocketCompressionConfiguration());
    }

    @Test
    void nestedCopiesKeepTheirDefaultsForAbsentValues() {
        var pool = new HttpClientConfiguration.ConnectionPoolConfiguration() {
            @Override
            public ConnectionLocality getConnectionLocality() {
                return null;
            }

            @Override
            public PoolVersion getVersion() {
                return null;
            }
        };
        var http2 = new HttpClientConfiguration.Http2ClientConfiguration();
        http2.setInitialWindowSize(null);
        http2.setInitialConnectionWindowSize(null);
        var original = new DefaultHttpClientConfiguration() {
            @Override
            public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
                return pool;
            }

            @Override
            public Http2ClientConfiguration getHttp2Configuration() {
                return http2;
            }
        };

        var copy = original.copy();

        var defaults = new HttpClientConfiguration.ConnectionPoolConfiguration();
        assertEquals(defaults.getConnectionLocality(), copy.getConnectionPoolConfiguration().getConnectionLocality());
        assertEquals(defaults.getVersion(), copy.getConnectionPoolConfiguration().getVersion());
        assertTrue(copy.getConnectionPoolConfiguration().getAcquireTimeout().isEmpty());
        assertNull(copy.getHttp2Configuration().getInitialWindowSize());
        assertNull(copy.getHttp2Configuration().getInitialConnectionWindowSize());
    }

    @Test
    void copyingACopyKeepsItsChanges() {
        var first = new DefaultHttpClientConfiguration().copy();
        first.setFollowRedirects(false);
        first.getConnectionPoolConfiguration().setEnabled(false);
        first.getHttp2Configuration().setMaxHeaderListSize(1234);
        first.getWebSocketCompressionConfiguration().setEnabled(false);
        first.getSslConfiguration().getKeyStore().setPath("first.p12");

        var second = first.copy();
        second.getConnectionPoolConfiguration().setMaxPendingAcquires(3);

        assertFalse(second.isFollowRedirects());
        assertFalse(second.getConnectionPoolConfiguration().isEnabled());
        assertEquals(1234, second.getHttp2Configuration().getMaxHeaderListSize());
        assertFalse(second.getWebSocketCompressionConfiguration().isEnabled());
        assertEquals("first.p12", second.getSslConfiguration().getKeyStore().getPath().orElseThrow());
        assertNotSame(first.getConnectionPoolConfiguration(), second.getConnectionPoolConfiguration());
        assertNotSame(first.getHttp2Configuration(), second.getHttp2Configuration());
        assertNotSame(first.getSslConfiguration(), second.getSslConfiguration());
        assertEquals(Integer.MAX_VALUE, first.getConnectionPoolConfiguration().getMaxPendingAcquires());
    }

    @Test
    void theCopyCountsItsConcurrentRequestsSeparately() {
        var original = new DefaultHttpClientConfiguration();
        original.setMaxConcurrentRequests(3);
        // fixes the limit of the original
        var limiter = original.getConcurrencyLimiter();

        HttpClientConfiguration copy = original.copy();
        assertEquals(3, copy.getMaxConcurrentRequests());
        copy.setMaxConcurrentRequests(4);

        assertNotSame(limiter, copy.getConcurrencyLimiter());
        assertEquals(4, copy.getConcurrencyLimiter().getMaxConcurrent());
        assertEquals(3, limiter.getMaxConcurrent());
    }

    /**
     * The getter guard only sees getters: a new field without a getter would escape it.
     */
    @Test
    void everySettingHasAGetter() {
        Set<String> getters = new TreeSet<>();
        for (Method method : HttpClientConfiguration.class.getDeclaredMethods()) {
            getters.add(method.getName());
        }
        Set<String> withoutGetter = new TreeSet<>();
        for (Field field : HttpClientConfiguration.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic() || NOT_SETTINGS.contains(field.getName())) {
                continue;
            }
            String suffix = Character.toUpperCase(field.getName().charAt(0)) + field.getName().substring(1);
            if (!getters.contains("get" + suffix) && !getters.contains("is" + suffix)) {
                withoutGetter.add(field.getName());
            }
        }
        assertEquals(Set.of(), withoutGetter, "Fields of HttpClientConfiguration without a getter: " + withoutGetter
            + ". Add a getter, so that copiesEveryCommonSettingThroughItsGetter checks that HttpClientConfigurationCopy copies it.");
    }

    @Test
    void tlsSettingsOfTheClientAndItsProxyAreIndependent() {
        var original = new DefaultHttpClientConfiguration();
        var client = new ClientSslConfiguration();
        client.setProtocols(new String[]{"TLSv1.3"});
        client.getKey().setAlias("client");
        client.getKeyStore().setPath("client.p12");
        original.setSslConfiguration(client);
        var proxy = new SslConfiguration();
        proxy.getTrustStore().setPath("proxy.p12");
        original.setProxySslConfiguration(proxy);

        var copy = original.copy();
        var tls = (ClientSslConfiguration) copy.getSslConfiguration();
        assertEquals("client", tls.getKey().getAlias().orElseThrow());
        assertEquals("client.p12", tls.getKeyStore().getPath().orElseThrow());
        assertEquals("proxy.p12", copy.getProxySslConfiguration().orElseThrow().getTrustStore().getPath().orElseThrow());
        tls.getKey().setAlias("other");
        tls.getKeyStore().setPath("other.p12");
        tls.getProtocols().orElseThrow()[0] = "TLSv1.2";
        tls.setEndpointIdentification(false);
        copy.getProxySslConfiguration().orElseThrow().getTrustStore().setPath("other.p12");

        assertEquals("client", client.getKey().getAlias().orElseThrow());
        assertEquals("client.p12", client.getKeyStore().getPath().orElseThrow());
        assertEquals("TLSv1.3", client.getProtocols().orElseThrow()[0]);
        assertTrue(client.isEndpointIdentification());
        assertEquals("proxy.p12", proxy.getTrustStore().getPath().orElseThrow());
    }

    static final class TestThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable runnable) {
            return new Thread(runnable);
        }
    }
}
