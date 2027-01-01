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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompilerLockTest {

    @Test
    void theModuleCarriesTheLockThatPinsTheCompilerItIsWrittenFor() throws IOException {
        String lock;
        try (InputStream in = TscApiClient.class.getClassLoader().getResourceAsStream("META-INF/micronaut/typescript/package-lock.json")) {
            assertNotNull(in);
            lock = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        Matcher compilers = Pattern.compile("\"node_modules/@typescript/typescript-[a-z0-9-]+\": \\{\\s*\"version\": \"([^\"]+)\"").matcher(lock);
        int count = 0;
        while (compilers.find()) {
            assertEquals(TscApiClient.COMPILER_VERSION, compilers.group(1), compilers.group());
            count++;
        }
        assertTrue(count >= 4, "the compilers of the platforms: " + count);
        assertTrue(lock.contains("\"node_modules/vitest\": {"));
    }
}
