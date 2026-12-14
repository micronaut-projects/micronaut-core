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

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.core.annotation.Internal;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.runtime.server.event.ServerStartupEvent;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Writes the address of the primary server to the file that {@value TypeScriptApplication#SERVER_ADDRESS_FILE} names
 * once it listens, so that the process that started the application, with {@code micronaut.server.port} set to
 * {@code -1}, learns the port it listens on from the application itself, and not from a probe of a port that another
 * process may have taken. Another server the application starts, as a Netty server on another port, publishes that it
 * started too, and is not the one the file names. The file is written whole under another name and moved to its own,
 * so that what reads it never sees part of it. Where it cannot be written the start of the server fails, so that what
 * waits for the file learns that the application did not start rather than waiting for as long as it may.
 */
@Singleton
@Internal
@Requires(property = TypeScriptApplication.SERVER_ADDRESS_FILE)
final class ServerAddressFile implements ApplicationEventListener<ServerStartupEvent> {

    private final @Nullable Path file;
    private final BeanProvider<EmbeddedServer> primary;

    ServerAddressFile(JsConfiguration configuration, BeanProvider<EmbeddedServer> primary) {
        String named = configuration.getServerAddressFile();
        // a blank name names no file
        this.file = named == null ? null : Path.of(named).toAbsolutePath();
        this.primary = primary;
    }

    @Override
    public void onApplicationEvent(ServerStartupEvent event) {
        EmbeddedServer server = event.getSource();
        // the server the context has as its bean, and not another one it started
        if (file == null || primary.find(null).filter(found -> found == server).isEmpty()) {
            return;
        }
        try {
            write(file, server.getURI() + "\n");
        } catch (IOException e) {
            // what waits for the address would wait for as long as it may: the start fails, and the process with it
            throw new UncheckedIOException("The address of the server could not be written to " + file + ": " + e.getMessage(), e);
        }
    }

    static void write(Path file, String text) throws IOException {
        Path directory = file.getParent();
        Files.createDirectories(directory);
        Path written = Files.createTempFile(directory, file.getFileName().toString(), ".tmp");
        try {
            Files.writeString(written, text, StandardCharsets.UTF_8);
            try {
                Files.move(written, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(written, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(written);
        }
    }
}
