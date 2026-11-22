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
 * A compiler that does not answer is ended when a request takes longer than the timeout (BL25).
 */
@DisabledOnOs(OS.WINDOWS)
class TscApiClientTimeoutTest {

    @Test
    void aRequestThatTakesLongerThanTheTimeoutEndsTheProcessAndFails(@TempDir Path directory) throws IOException {
        // a compiler that reads nothing and answers nothing, as one that hangs
        Path hanging = directory.resolve("tsc");
        Files.writeString(hanging, "#!/bin/sh\nexec sleep 600\n");
        Files.setPosixFilePermissions(hanging, PosixFilePermissions.fromString("rwxr-xr-x"));

        long started = System.nanoTime();
        TscApiException failure = assertThrows(TscApiException.class, () -> TscApiClient.start(hanging, directory, Duration.ofSeconds(1)));
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertTrue(failure.getMessage().contains("did not answer within 1 seconds"), failure.getMessage());
        assertTrue(failure.getMessage().contains(TscApiClient.TIMEOUT_PROPERTY), failure.getMessage());
        // the same request would take as long in another process, so it is not taken for a lost connection
        assertFalse(failure.isConnectionLost());
        assertTrue(took.compareTo(Duration.ofSeconds(30)) < 0, took.toString());
    }
}
