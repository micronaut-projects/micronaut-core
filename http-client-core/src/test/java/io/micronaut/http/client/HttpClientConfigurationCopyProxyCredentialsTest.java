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

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.net.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proxy credentials from system properties are read by the copy itself, for its own proxy type, and
 * never become explicit settings. Isolated because it changes system properties.
 */
@Isolated
class HttpClientConfigurationCopyProxyCredentialsTest {
    private static final List<String> PROPERTIES = List.of("http.proxyUser", "http.proxyPassword", "socks.proxyUser", "socks.proxyPassword");
    private final Map<String, @Nullable String> saved = new LinkedHashMap<>();

    @BeforeEach
    void saveProperties() {
        for (String property : PROPERTIES) {
            saved.put(property, System.getProperty(property));
        }
    }

    @AfterEach
    void restoreProperties() {
        saved.forEach((property, value) -> {
            if (value == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, value);
            }
        });
    }

    @Test
    void theCopyReadsSystemPropertyCredentialsForItsOwnProxyType() {
        System.setProperty("http.proxyUser", "http-user");
        System.setProperty("http.proxyPassword", "http-password");
        System.setProperty("socks.proxyUser", "socks-user");
        System.setProperty("socks.proxyPassword", "socks-password");
        var original = new DefaultHttpClientConfiguration();
        original.setProxyType(Proxy.Type.HTTP);

        HttpClientConfiguration copy = original.copy();
        assertEquals("http-user", copy.getProxyUsername().orElseThrow());
        assertEquals("http-password", copy.getProxyPassword().orElseThrow());

        copy.setProxyType(Proxy.Type.SOCKS);
        assertEquals("socks-user", copy.getProxyUsername().orElseThrow());
        assertEquals("socks-password", copy.getProxyPassword().orElseThrow());

        System.clearProperty("socks.proxyUser");
        System.clearProperty("socks.proxyPassword");
        assertTrue(copy.getProxyUsername().isEmpty());
        assertTrue(copy.getProxyPassword().isEmpty());
        assertEquals("http-user", original.getProxyUsername().orElseThrow());
    }
}
