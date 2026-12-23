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

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.ssl.ClientSslConfiguration;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;

class ServiceHttpClientConfigurationCopyTest {

    @Test
    void copiesTheCommonSettingsOfAServiceIntoAPlainConfiguration() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.http.services.foo.url", "http://localhost:1",
            "micronaut.http.services.foo.read-timeout", "7s",
            "micronaut.http.services.foo.follow-redirects", false,
            "micronaut.http.services.foo.pool.max-pending-acquires", 9,
            "micronaut.http.services.foo.http2.max-header-list-size", 1234,
            "micronaut.http.services.foo.ssl.key-store.path", "foo.p12"))) {
            var service = context.getBean(ServiceHttpClientConfiguration.class, Qualifiers.byName("foo"));

            HttpClientConfiguration copy = service.copy();

            assertFalse(copy instanceof ServiceHttpClientConfiguration);
            assertEquals(Duration.ofSeconds(7), copy.getReadTimeout().orElseThrow());
            assertFalse(copy.isFollowRedirects());
            assertEquals(9, copy.getConnectionPoolConfiguration().getMaxPendingAcquires());
            assertNotSame(service.getConnectionPoolConfiguration(), copy.getConnectionPoolConfiguration());
            assertEquals(1234, copy.getHttp2Configuration().getMaxHeaderListSize());
            assertNotSame(service.getHttp2Configuration(), copy.getHttp2Configuration());
            var tls = assertInstanceOf(ClientSslConfiguration.class, copy.getSslConfiguration());
            assertEquals("foo.p12", tls.getKeyStore().getPath().orElseThrow());
            assertNotSame(service.getSslConfiguration(), tls);
            assertEquals(service.getSslConfiguration().isEnabled(), tls.isEnabled());
        }
    }

    @Test
    void aServiceInheritsThePoolAndHttp2SettingsOfTheDefaultConfiguration() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.http.client.pool.max-pending-acquires", 7,
            "micronaut.http.client.pool.acquire-timeout", "3s",
            "micronaut.http.client.http2.max-header-list-size", 4321,
            "micronaut.http.services.foo.url", "http://localhost:1"))) {
            var service = context.getBean(ServiceHttpClientConfiguration.class, Qualifiers.byName("foo"));

            assertEquals(7, service.getConnectionPoolConfiguration().getMaxPendingAcquires());
            assertEquals(Duration.ofSeconds(3), service.getConnectionPoolConfiguration().getAcquireTimeout().orElseThrow());
            assertEquals(4321, service.getHttp2Configuration().getMaxHeaderListSize());
        }
    }
}
