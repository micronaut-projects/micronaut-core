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
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TypeScriptToolVersionsTest {

    // an exact version, as Renovate pins one: no range, no tag
    private static final Pattern EXACT = Pattern.compile("[0-9]+\\.[0-9]+\\.[0-9]+(-[0-9A-Za-z.]+)?");

    @TempDir
    Path directory;

    @Test
    void theCompilerIsTheVersionThePackagesOfEveryPlatformPin() throws IOException {
        TypeScriptToolVersions versions = read("""
            {"dependencies": {"vitest": "5.1.0"},
             "optionalDependencies": {"@typescript/typescript-linux-x64": "7.1.0-beta", "@typescript/typescript-darwin-arm64": "7.1.0-beta"}}""");

        assertEquals("7.1.0-beta", versions.compiler());
        assertEquals(Map.of("vitest", "5.1.0", "@typescript/typescript-linux-x64", "7.1.0-beta", "@typescript/typescript-darwin-arm64", "7.1.0-beta"),
            versions.dependencies());
    }

    @Test
    void compilersOfDifferentReleasesAreRefused() throws IOException {
        TypeScriptToolVersions versions = read("""
            {"optionalDependencies": {"@typescript/typescript-linux-x64": "7.1.0-beta", "@typescript/typescript-darwin-arm64": "7.1.0"}}""");

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, versions::compiler);
        assertTrue(failure.getMessage().contains("different versions"), failure.getMessage());
    }

    @Test
    void noCompilerIsRefused() throws IOException {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, read("{\"dependencies\": {\"vitest\": \"5.1.0\"}}")::compiler);
        assertTrue(failure.getMessage().contains("No package of the TypeScript compiler"), failure.getMessage());
    }

    // What Renovate keeps true when it updates the package and its lock, and what an update by hand could break: the
    // lock is of this package.json, every version is exact, and the lock installs that version.
    @Test
    void thePackageOfTheRepositoryAgreesWithItsLock() {
        File packageFile = new File(System.getProperty("micronaut.typescript.test.package"));
        File lockFile = new File(System.getProperty("micronaut.typescript.test.lock"));
        TypeScriptToolVersions declared = TypeScriptToolVersions.read(packageFile);
        NpmLock lock = NpmLock.read(lockFile);

        assertEquals(declared.dependencies(), TypeScriptToolVersions.ofLock(lockFile).dependencies(),
            lockFile + " is not the lock of " + packageFile + ": run npm install --package-lock-only --ignore-scripts in its directory");
        declared.dependencies().forEach((name, version) -> {
            assertTrue(EXACT.matcher(version).matches(), name + " is pinned at " + version + ", which is no exact version");
            assertTrue(lock.packages().stream().anyMatch(pkg -> pkg.path().equals("node_modules/" + name) && pkg.version().equals(version)),
                lockFile + " does not install " + name + " " + version);
        });
        declared.compiler();
    }

    private TypeScriptToolVersions read(String json) throws IOException {
        Path file = directory.resolve("package.json");
        Files.writeString(file, json);
        return TypeScriptToolVersions.read(file.toFile());
    }
}
