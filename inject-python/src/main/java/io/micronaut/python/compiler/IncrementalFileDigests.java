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
package io.micronaut.python.compiler;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Cached streaming SHA-256 digests for classpath and compiler inputs.
 */
final class IncrementalFileDigests {
    private static final int MAX_GLOBAL_FILE_DIGESTS = 8192;
    private static final Map<Path, FileDigest> GLOBAL_FILE_DIGESTS = new ConcurrentHashMap<>();

    private IncrementalFileDigests() {
    }

    static void updateFile(MessageDigest digest, Path file) {
        try {
            Path normalized = file.toAbsolutePath().normalize();
            long size = Files.size(normalized);
            long modified = Files.getLastModifiedTime(normalized).to(TimeUnit.NANOSECONDS);
            FileDigest cached = GLOBAL_FILE_DIGESTS.get(normalized);
            String value;
            if (cached != null && cached.size() == size && cached.modified() == modified) {
                value = cached.digest();
            } else {
                value = sha256Hex(normalized);
                if (GLOBAL_FILE_DIGESTS.size() >= MAX_GLOBAL_FILE_DIGESTS) {
                    GLOBAL_FILE_DIGESTS.clear();
                }
                GLOBAL_FILE_DIGESTS.put(normalized, new FileDigest(size, modified, value));
            }
            digest.update(value.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
        } catch (IOException e) {
            throw new PyronautCompilerException("Failed to fingerprint " + file + ": " + e.getMessage());
        }
    }

    static String sha256Hex(Path file) throws IOException {
        MessageDigest fileDigest = sha256Digest();
        byte[] buffer = new byte[8192];
        try (InputStream input = Files.newInputStream(file)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                fileDigest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(fileDigest.digest());
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 digest unavailable", e);
        }
    }

    private record FileDigest(long size, long modified, String digest) {
    }
}
