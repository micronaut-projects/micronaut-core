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
package io.micronaut.typescript.compiler.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client of a compiler that answers what it should not, or does not answer, fails with what went wrong, and tells
 * a request that took too long from a later one that finds the process gone.
 */
@DisabledOnOs(OS.WINDOWS)
class TscApiClientProtocolTest {

    // the answer to initialize, a tuple of the type of a response, the name of the method and the payload null
    private static final String INITIALIZED = "\\223\\004\\304\\012initialize\\304\\004null";

    private static Path script(Path directory, String body) throws IOException {
        Path script = directory.resolve("tsc");
        Files.writeString(script, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        return script;
    }

    @Test
    void aRequestAfterOneThatTookTooLongFindsTheConnectionLost(@TempDir Path directory) throws IOException {
        // a compiler that answers initialize and then nothing
        Path hanging = script(directory, "printf '" + INITIALIZED + "'\nexec sleep 600");
        try (TscApiClient client = TscApiClient.start(hanging, directory, Duration.ofSeconds(1))) {
            TscApiException timedOut = assertThrows(TscApiException.class, () -> client.request("getSourceFile", null));
            assertTrue(timedOut.getMessage().contains("did not answer within 1 seconds"), timedOut.getMessage());
            assertFalse(timedOut.isConnectionLost());

            TscApiException next = assertThrows(TscApiException.class, () -> client.request("getSourceFile", null));
            assertTrue(next.isConnectionLost(), next.getMessage());
            assertFalse(next.getMessage().contains("did not answer"), next.getMessage());
        }
    }

    @Test
    void anAnswerToAnotherRequestIsALostConnection(@TempDir Path directory) throws IOException {
        Path other = script(directory, "printf '\\223\\004\\304\\005other\\304\\004null'\nexec sleep 600");

        TscApiException failure = assertThrows(TscApiException.class, () -> TscApiClient.start(other, directory, Duration.ofSeconds(30)));

        assertTrue(failure.getMessage().contains("answered other to a request of initialize"), failure.getMessage());
        assertTrue(failure.isConnectionLost());
    }

    @Test
    void binaryDataOfALengthNoArrayHoldsIsRefused(@TempDir Path directory) throws IOException {
        Path other = script(directory, "printf '\\223\\004\\304\\012initialize\\306\\377\\377\\377\\377'\nexec sleep 600");

        TscApiException failure = assertThrows(TscApiException.class, () -> TscApiClient.start(other, directory, Duration.ofSeconds(30)));

        assertTrue(failure.getMessage().contains("4294967295 bytes"), failure.getMessage());
        assertTrue(failure.isConnectionLost());
    }

    @Test
    void aCompilerThatDoesNotSayItsVersionInTimeIsEnded(@TempDir Path directory) throws IOException {
        // the child holds the output open after the script is ended
        Path hanging = script(directory, "sleep 600");

        long started = System.nanoTime();
        TscApiException failure = assertThrows(TscApiException.class, () -> TscApiClient.version(hanging, Duration.ofSeconds(1)));
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertTrue(failure.getMessage().contains("did not say which version it is within 1 seconds"), failure.getMessage());
        assertTrue(took.compareTo(Duration.ofSeconds(20)) < 0, took.toString());
    }

    @Test
    void aCompilerThatFailsWhenAskedForItsVersionIsRefused(@TempDir Path directory) throws IOException {
        Path failing = script(directory, "echo 'Version 7.1.0-beta'\nexit 3");

        TscApiException failure = assertThrows(TscApiException.class, () -> TscApiClient.version(failing));

        assertTrue(failure.getMessage().contains("failed with exit code 3"), failure.getMessage());
    }
}
