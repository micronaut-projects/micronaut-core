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
package io.micronaut.context.typescript;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.server.netty.NettyEmbeddedServer;
import io.micronaut.http.server.netty.NettyEmbeddedServerFactory;
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration;
import io.micronaut.runtime.ApplicationConfiguration;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerAddressFileTest {

    @Test
    void theServerWritesTheAddressItListensOnOnceItListens(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("state").resolve("server-address");
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.server.port", -1,
            TypeScriptApplication.SERVER_ADDRESS_FILE, file.toString()))) {
            assertFalse(Files.exists(file), "written before the server listens");
            EmbeddedServer server = context.getBean(EmbeddedServer.class);
            server.start();

            URI address = URI.create(Files.readString(file).strip());
            assertEquals(server.getURI(), address);
            assertTrue(address.getPort() > 0);
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("localhost", address.getPort()), 5_000);
            }
            try (Stream<Path> written = Files.list(file.getParent())) {
                assertEquals(List.of(file), written.toList(), "a temporary file was left beside it");
            }
        }
    }

    @Test
    void anotherServerThatStartsBeforeThePrimaryOneIsNotTheOneWritten(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("server-address");
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.server.port", -1,
            TypeScriptApplication.SERVER_ADDRESS_FILE, file.toString()))) {
            NettyEmbeddedServer secondary = secondary(context);
            try {
                secondary.start();
                assertFalse(Files.exists(file), "the address of another server was written");

                EmbeddedServer primary = context.getBean(EmbeddedServer.class);
                primary.start();
                assertEquals(primary.getURI(), URI.create(Files.readString(file).strip()));
                assertNotEquals(secondary.getPort(), primary.getPort());
            } finally {
                secondary.stop();
            }
        }
    }

    @Test
    void anotherServerThatStartsAfterThePrimaryOneLeavesItsAddress(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("server-address");
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.server.port", -1,
            TypeScriptApplication.SERVER_ADDRESS_FILE, file.toString()))) {
            EmbeddedServer primary = context.getBean(EmbeddedServer.class);
            primary.start();
            NettyEmbeddedServer secondary = secondary(context);
            try {
                secondary.start();
                assertEquals(primary.getURI(), URI.create(Files.readString(file).strip()));
            } finally {
                secondary.stop();
            }
        }
    }

    @Test
    void theFileIsAPropertyOfTheRunTime() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(TypeScriptApplication.SERVER_ADDRESS_FILE, " build/address "))) {
            assertEquals("build/address", context.getBean(JsConfiguration.class).getServerAddressFile());
        }
    }

    // a server on a port of its own, as an application starts beside its primary one
    private static NettyEmbeddedServer secondary(ApplicationContext context) {
        NettyHttpServerConfiguration configuration = new NettyHttpServerConfiguration(context.getBean(ApplicationConfiguration.class));
        configuration.setPort(-1);
        return context.getBean(NettyEmbeddedServerFactory.class).build(configuration);
    }

    @Test
    void anAddressThatWasThereIsReplacedWhole(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("server-address");
        Files.writeString(file, "http://localhost:1\nmore of an earlier run\n");

        ServerAddressFile.write(file, "http://localhost:53124\n");

        assertEquals("http://localhost:53124\n", Files.readString(file));
        try (Stream<Path> written = Files.list(directory)) {
            assertEquals(List.of(file), written.toList());
        }
    }

    @Test
    void theStartFailsWhereTheAddressCannotBeWritten(@TempDir Path directory) throws IOException {
        // a file where its directory would be
        Path blocked = Files.writeString(directory.resolve("blocked"), "");
        Path file = blocked.resolve("server-address");
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.server.port", -1,
            TypeScriptApplication.SERVER_ADDRESS_FILE, file.toString()))) {
            EmbeddedServer server = context.getBean(EmbeddedServer.class);
            RuntimeException failed = assertThrows(RuntimeException.class, server::start);
            assertTrue(causes(failed).anyMatch(UncheckedIOException.class::isInstance), failed::toString);
        }
    }

    private static Stream<Throwable> causes(Throwable failure) {
        return Stream.iterate(failure, Objects::nonNull, Throwable::getCause);
    }

    @Test
    void noAddressIsWrittenWhereNoFileIsNamed() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.server.port", -1))) {
            assertFalse(context.containsBean(ServerAddressFile.class));
        }
    }
}
