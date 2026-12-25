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
package io.micronaut.typescript.compiler;

import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.compiler.api.TscApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The protocol the compiler is driven by belongs to one release: a compiler of another release is refused when it is
 * started, with its version.
 */
class TypeScriptCompilerVersionTest {

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aCompilerOfAnotherReleaseIsRefusedWithItsVersion(@TempDir Path directory) throws IOException {
        Path other = directory.resolve("tsc");
        Files.writeString(other, "#!/bin/sh\necho 'Version 7.0.2'\n");
        Files.setPosixFilePermissions(other, PosixFilePermissions.fromString("rwxr-xr-x"));

        TscApiException failure = assertThrows(TscApiException.class, () -> TypeScriptCompiler.start(other, directory.resolve("project")));

        assertTrue(failure.getMessage().contains("is version 7.0.2"), failure.getMessage());
        assertTrue(failure.getMessage().contains("works with " + TscApiClient.COMPILER_VERSION + " alone"), failure.getMessage());
        assertTrue(failure.getMessage().contains(TypeScriptCompiler.ANY_VERSION_PROPERTY), failure.getMessage());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void anExecutableThatIsNoCompilerIsRefused(@TempDir Path directory) throws IOException {
        Path other = directory.resolve("tsc");
        Files.writeString(other, "#!/bin/sh\necho 'usage: something else'\n");
        Files.setPosixFilePermissions(other, PosixFilePermissions.fromString("rwxr-xr-x"));

        TscApiException failure = assertThrows(TscApiException.class, () -> TypeScriptCompiler.start(other, directory.resolve("project")));

        assertTrue(failure.getMessage().contains("does not say which version"), failure.getMessage());
    }

    @Test
    @EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
    void theCompilerOfTheBuildIsTheReleaseTheClientSpeaks() {
        assertEquals(TscApiClient.COMPILER_VERSION, TscApiClient.version(Path.of(System.getProperty("micronaut.typescript.tsc"))));
    }
}
