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
package io.micronaut.typescript.typings;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The types of the JDK a build declares: those its sources import.
 */
class JdkTypesTest {

    @Test
    void theTypesOfTheJdkThatSourcesImportAreRead() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("""
            import { MessageDigest } from "java:java.security";
            import { type Path, Paths as P } from "java:java.nio.file";
            import type { TimeUnit } from 'java:java.util.concurrent';
            import { Controller } from "java:io.micronaut.http.annotation";
            import { Missing } from "java:java.util";
            """, """
            import {
                Duration,
                Instant
            } from "java:java.time";
            """), List.of("java.lang.Runnable"));

        assertEquals(List.of("java.lang.Runnable", "java.security.MessageDigest", "java.nio.file.Path", "java.nio.file.Paths",
            "java.util.concurrent.TimeUnit", "java.time.Duration", "java.time.Instant"), List.copyOf(types.keySet()));
        assertTrue(types.values().stream().allMatch(bytes -> bytes.length > 4 && (bytes[0] & 0xFF) == 0xCA && (bytes[1] & 0xFF) == 0xFE));
    }

    @Test
    void anImportedTypeOfTheJdkIsDeclared() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { MessageDigest } from \"java:java.security\";"), List.of());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());

        String security = result.files().get("java/java.security.d.ts");
        assertTrue(security.contains("declare module \"java:java.security\" {"), security);
        assertTrue(security.contains("class MessageDigest"), security);
        assertTrue(security.contains("static getInstance(arg0: string): MessageDigest;"), security);
    }
}
