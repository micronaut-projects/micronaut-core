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
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ThreadFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpClientConfigurationCopyTest {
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

        assertTrue(original.isFollowRedirects());
        assertTrue(original.getConnectionPoolConfiguration().isEnabled());
        assertEquals(1234, original.getHttp2Configuration().getMaxHeaderListSize());
        assertFalse(original.getWebSocketCompressionConfiguration().isEnabled());
        assertEquals(Map.of("TCP_NODELAY", true), original.getChannelOptions());
        assertEquals(List.of("h2", "http/1.1"), original.getAlpnModes());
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
