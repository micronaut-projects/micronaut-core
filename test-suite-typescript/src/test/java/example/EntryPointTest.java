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
package example;

import io.micronaut.context.typescript.TypeScriptApplication;
import io.micronaut.core.io.socket.SocketUtils;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An application written in TypeScript is started by the main class of the run time, in a process of its own,
 * which runs the main.ts of the application where it has one.
 */
class EntryPointTest {

    @Test
    void theMainClassOfTheRunTimeStartsTheApplication(@TempDir Path directory) throws Exception {
        int port = SocketUtils.findAvailableTcpPort();
        Path log = directory.resolve("application.log");
        Process application = new ProcessBuilder(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"),
            TypeScriptApplication.class.getName(), "-micronaut.server.port=" + port))
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/example/hello/Sam")).build();
            String answer = null;
            for (int tries = 0; tries < 300 && answer == null && application.isAlive(); tries++) {
                try {
                    answer = client.send(request, HttpResponse.BodyHandlers.ofString()).body();
                } catch (IOException e) {
                    TimeUnit.MILLISECONDS.sleep(100);
                }
            }
            assertEquals("Hello Sam from TypeScript", answer, () -> read(log));
            // the main.ts of the suite said so, and built the application without its banner
            String written = read(log);
            assertTrue(written.contains("main.ts starts the application with 1 argument(s)"), written);
            assertFalse(written.contains("__  __ _"), written);
        } finally {
            application.destroy();
            application.waitFor(20, TimeUnit.SECONDS);
            application.destroyForcibly();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"greet", "greet-class"})
    void theMainOfAnApplicationRunsABeanAsACommandLineToolAndEndsWithItsStatus(String command, @TempDir Path directory) throws Exception {
        Path log = directory.resolve("tool.log");
        Process tool = new ProcessBuilder(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"),
            TypeScriptApplication.class.getName(), command, "Sam"))
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(tool.waitFor(60, TimeUnit.SECONDS), () -> read(log));
            String written = read(log);
            // the bean answered how long the name is, which main.ts returned once it had closed its context
            assertEquals(3, tool.exitValue(), written);
            assertTrue(written.contains("Hello Sam"), written);
            assertFalse(written.contains("main.ts starts the application"), written);
        } finally {
            tool.destroyForcibly();
        }
    }

    @Test
    void theMainOfAnApplicationNamesClassesThatHaveAJavaClassOrInterface(@TempDir Path directory) throws Exception {
        Path log = directory.resolve("tool.log");
        Process tool = new ProcessBuilder(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"),
            TypeScriptApplication.class.getName(), "classes"))
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(tool.waitFor(60, TimeUnit.SECONDS), () -> read(log));
            String written = read(log);
            assertEquals(2, tool.exitValue(), written);
            assertTrue(written.contains("Attention. "), written);
            assertFalse(written.contains("main.ts starts the application"), written);
        } finally {
            tool.destroyForcibly();
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return e.toString();
        }
    }
}
