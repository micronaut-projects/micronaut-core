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
package io.micronaut.build.internal.typescript;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class NpmIntegrityTest {

    // printf 'hello' | openssl dgst -sha512 -binary | base64
    private static final String HELLO = "sha512-m3HSJL1i83hdltRq0+o9czGb+8KJDKra4t/3JRlnPKcjI8PZm6XBHXx6zG4UuMXaDEZjR1wuXDre9G9zvN7AQw==";
    // printf 'other' | openssl dgst -sha512 -binary | base64
    private static final String OTHER = "sha512-4lrDhF+MvhKAGi36WonUxV3EeQDztu3Jqe5ZDzwrkxL2ZdADnJOCi3tY8zlQvIF6CVWpxQAKjT4oBWnwh0XKaA==";

    @TempDir
    Path directory;

    @Test
    void theValueOfAFileIsItsSha512InBase64() throws IOException {
        assertEquals(HELLO, NpmIntegrity.of(file("hello")));
    }

    @Test
    void aFileWithThePinnedHashIsAccepted() throws IOException {
        assertTrue(NpmIntegrity.matches(file("hello"), HELLO));
        assertTrue(NpmIntegrity.matches(file("hello"), "sha1-qvTGHdzF6KLavt4PO0gs2a6pQ00= " + HELLO));
        assertTrue(NpmIntegrity.matches(file("hello"), OTHER + " " + HELLO + "?opt"));
    }

    @Test
    void aFileWithAnotherHashIsRefused() throws IOException {
        assertFalse(NpmIntegrity.matches(file("hello!"), HELLO));
        assertFalse(NpmIntegrity.matches(file("hello"), OTHER));
        assertFalse(NpmIntegrity.matches(file(""), HELLO));
    }

    @Test
    void aValueWithoutSha512IsRefused() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> NpmIntegrity.matches(file("hello"), "sha1-qvTGHdzF6KLavt4PO0gs2a6pQ00="));
        assertTrue(failure.getMessage().contains("has no sha512 hash"), failure.getMessage());
    }

    @Test
    void theCompilerTarballHasTheHashTheLockOfTheRepositoryPinsAndATamperedCopyHasNot() throws IOException {
        String named = System.getProperty("micronaut.typescript.test.compiler-tarball");
        assumeTrue(named != null, "-Pmicronaut.typescript.test.compiler-tarball names no tarball");
        Path tarball = Path.of(named);
        NpmLock.Package compiler = CompilerTarball.pinnedBy(tarball, new File(System.getProperty("micronaut.typescript.test.lock")));

        assertTrue(NpmIntegrity.matches(tarball, compiler.integrity()));

        byte[] bytes = Files.readAllBytes(tarball);
        bytes[bytes.length / 2] ^= 1;
        Path tampered = directory.resolve("tampered.tgz");
        Files.write(tampered, bytes);
        assertFalse(NpmIntegrity.matches(tampered, compiler.integrity()));
    }

    private Path file(String content) throws IOException {
        Path file = directory.resolve("file");
        Files.writeString(file, content);
        return file;
    }
}
