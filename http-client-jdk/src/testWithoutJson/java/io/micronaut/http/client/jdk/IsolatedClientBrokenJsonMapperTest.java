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

import io.micronaut.core.type.Argument;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.netty.DefaultHttpClient;
import io.micronaut.http.client.netty.NettyHttpClientFactory;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonMapperSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("resource") // creating the client fails
class IsolatedClientBrokenJsonMapperTest {
    /**
     * The factories keep the handlers of their isolated clients in static fields: load them in a
     * class loader of their own, whose classpath also has a JSON mapper that fails at first.
     */
    @Test
    void theFactoriesReportAJsonMapperThatFailsAndUseItOnceItRecovers(@TempDir Path directory) throws Exception {
        Path service = directory.resolve("META-INF/services/" + JsonMapperSupplier.class.getName());
        Files.createDirectories(service.getParent());
        Files.writeString(service, RecoveringSupplier.class.getName());
        var urls = new ArrayList<URL>();
        urls.add(directory.toUri().toURL());
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            urls.add(Path.of(entry).toUri().toURL());
        }

        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            ((Runnable) loader.loadClass(Scenario.class.getName()).getConstructor().newInstance()).run();
        } catch (Throwable e) {
            // Gradle cannot report an exception whose classes come from the closed loader: it
            // would mark the test as skipped
            var trace = new StringWriter();
            e.printStackTrace(new PrintWriter(trace));
            throw new AssertionError(trace.toString());
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    public static final class Scenario implements Runnable {
        @Override
        public void run() {
            var configuration = new DefaultHttpClientConfiguration();
            var netty = new NettyHttpClientFactory();
            var jdk = new JdkHttpClientFactory();
            for (var factory : List.of(netty, jdk)) {
                var e = assertThrows(IllegalStateException.class, () -> factory.createIsolatedClient(configuration), factory.getClass().getName());
                assertEquals("broken mapper", e.getCause().getMessage());
            }

            RecoveringSupplier.broken = false;
            try (HttpClient nettyClient = netty.createIsolatedClient(configuration);
                 HttpClient jdkClient = jdk.createIsolatedClient(configuration)) {
                for (var handlers : List.of(((DefaultHttpClient) nettyClient).getHandlerRegistry(),
                    ((DefaultJdkHttpClient) jdkClient).getMessageBodyHandlerRegistry())) {
                    assertTrue(handlers.findReader(Argument.mapOf(String.class, Object.class), MediaType.APPLICATION_JSON_TYPE).isPresent(),
                        "a JSON reader after the mapper recovers");
                }
            }
        }
    }

    public static final class RecoveringSupplier implements JsonMapperSupplier {
        static boolean broken = true;

        @Override
        public JsonMapper get() {
            if (broken) {
                throw new IllegalArgumentException("broken mapper");
            }
            return (JsonMapper) Proxy.newProxyInstance(JsonMapper.class.getClassLoader(), new Class<?>[]{JsonMapper.class},
                (proxy, method, args) -> {
                    throw new UnsupportedOperationException(method.getName());
                });
        }
    }
}
