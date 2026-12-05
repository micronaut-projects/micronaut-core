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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;

/**
 * The {@code integrity} value of a package in {@code package-lock.json}: one or more hashes of the tarball, each the
 * name of the algorithm, a hyphen and the hash in Base64. Only SHA-512 is accepted.
 */
public final class NpmIntegrity {

    private static final String SHA512 = "sha512-";

    private NpmIntegrity() {
    }

    /**
     * @param file A file
     * @return The integrity value of the file
     * @throws IOException If the file cannot be read
     */
    public static String of(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-512");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        byte[] buffer = new byte[1 << 16];
        try (InputStream in = Files.newInputStream(file)) {
            for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                digest.update(buffer, 0, read);
            }
        }
        return SHA512 + Base64.getEncoder().encodeToString(digest.digest());
    }

    /**
     * @param file A file
     * @param integrity The value the lock pins
     * @return Whether the file has a SHA-512 hash the value names
     * @throws IOException If the file cannot be read
     * @throws IllegalArgumentException If the value has no SHA-512 hash
     */
    public static boolean matches(Path file, String integrity) throws IOException {
        List<String> pinned = Stream.of(integrity.trim().split("\\s+"))
            .filter(hash -> hash.startsWith(SHA512))
            // options may follow a hash after a question mark
            .map(hash -> hash.contains("?") ? hash.substring(0, hash.indexOf('?')) : hash)
            .toList();
        if (pinned.isEmpty()) {
            throw new IllegalArgumentException("The integrity value '" + integrity + "' has no sha512 hash");
        }
        byte[] actual = of(file).getBytes(StandardCharsets.US_ASCII);
        return pinned.stream().anyMatch(hash -> MessageDigest.isEqual(hash.getBytes(StandardCharsets.US_ASCII), actual));
    }
}
