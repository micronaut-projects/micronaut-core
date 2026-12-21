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
package io.micronaut.http.client.internal;

import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonMapperSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IsolatedClientSupportTest {
    private static final String SERVICE = "META-INF/services/" + JsonMapperSupplier.class.getName();

    @TempDir
    Path directory;

    @Test
    void returnsTheMapperOfTheClasspath() {
        assertNotNull(IsolatedClientSupport.defaultJsonMapper());
    }

    @Test
    void returnsNoMapperOnlyWithoutAProvider() {
        withProviders(List.of(), () -> assertNull(IsolatedClientSupport.defaultJsonMapper()));
    }

    @Test
    void reportsAProviderThatFailsToInitialize() throws IOException {
        URL provider = Files.writeString(directory.resolve("provider"), FailingSupplier.class.getName()).toUri().toURL();

        withProviders(List.of(provider), () -> {
            var e = assertThrows(IllegalStateException.class, IsolatedClientSupport::defaultJsonMapper);
            assertNotNull(e.getCause(), "the cause is kept");
            assertEquals("broken mapper", e.getCause().getMessage());
        });
    }

    private static void withProviders(List<URL> providers, Runnable test) {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(new ClassLoader(original) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                return name.equals(SERVICE) ? Collections.enumeration(providers) : super.getResources(name);
            }
        });
        try {
            test.run();
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    public static final class FailingSupplier implements JsonMapperSupplier {
        @Override
        public JsonMapper get() {
            throw new IllegalArgumentException("broken mapper");
        }
    }
}
