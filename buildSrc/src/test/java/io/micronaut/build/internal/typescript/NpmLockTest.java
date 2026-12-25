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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NpmLockTest {

    private static final NpmPlatform LINUX_X64 = new NpmPlatform("linux", "x64", "glibc");
    private static final NpmPlatform ALPINE_X64 = new NpmPlatform("linux", "x64", "musl");
    private static final NpmPlatform MAC_ARM64 = new NpmPlatform("darwin", "arm64", null);
    private static final NpmPlatform LINUX_ARM64 = new NpmPlatform("linux", "arm64", "glibc");
    private static final NpmPlatform WINDOWS_X64 = new NpmPlatform("win32", "x64", null);

    private static final String PINNED = "\"version\": \"1.0.0\", \"resolved\": \"https://registry.npmjs.org/x/-/x-1.0.0.tgz\", \"integrity\": \"sha512-AAAA\"";

    @TempDir
    Path directory;

    @Test
    void theHostIsNamedAsNpmNamesIt() {
        assertEquals(MAC_ARM64, NpmPlatform.of("Mac OS X", "aarch64", false));
        assertEquals(LINUX_X64, NpmPlatform.of("Linux", "amd64", false));
        assertEquals(ALPINE_X64, NpmPlatform.of("Linux", "x86_64", true));
        assertEquals(new NpmPlatform("linux", "arm64", "glibc"), NpmPlatform.of("Linux", "aarch64", false));
        assertEquals(WINDOWS_X64, NpmPlatform.of("Windows 11", "amd64", false));
    }

    @Test
    void theCompilerExecutableIsInThePackageOfThePlatform() {
        assertEquals("@typescript/typescript-linux-x64/lib/tsc", LINUX_X64.compilerExecutable());
        assertEquals("@typescript/typescript-darwin-arm64/lib/tsc", MAC_ARM64.compilerExecutable());
        assertEquals("@typescript/typescript-win32-x64/lib/tsc.exe", WINDOWS_X64.compilerExecutable());
    }

    @Test
    void aPackageIsReadWithWhereItIsInstalledAndWhatPinsIt() throws IOException {
        NpmLock lock = lock("""
            "node_modules/@vitest/spy": {"version": "5.1.0", "resolved": "https://registry.npmjs.org/@vitest/spy/-/spy-5.1.0.tgz", "integrity": "sha512-BBBB", "license": "MIT"},
            "node_modules/chai/node_modules/deep-eql": {"version": "4.0.2", "resolved": "https://registry.npmjs.org/deep-eql/-/deep-eql-4.0.2.tgz", "integrity": "sha512-CCCC"}
            """);

        NpmLock.Package spy = lock.packages().get(0);
        assertEquals("node_modules/@vitest/spy", spy.path());
        assertEquals("@vitest/spy", spy.name());
        assertEquals("@vitest/spy", spy.directory());
        assertEquals("5.1.0", spy.version());
        assertEquals("sha512-BBBB", spy.integrity());
        assertEquals("@vitest+spy-5.1.0.tgz", spy.tarballName());
        assertEquals("https://registry.npmjs.org/@vitest/spy/-/spy-5.1.0.tgz", spy.resolvedFrom(NpmLock.REGISTRY));
        assertEquals("http://mirror.example/npm/@vitest/spy/-/spy-5.1.0.tgz", spy.resolvedFrom("http://mirror.example/npm"));
        assertEquals("http://mirror.example/npm/@vitest/spy/-/spy-5.1.0.tgz", spy.resolvedFrom("http://mirror.example/npm/"));

        NpmLock.Package nested = lock.packages().get(1);
        assertEquals("deep-eql", nested.name());
        assertEquals("chai/node_modules/deep-eql", nested.directory());
        assertEquals(List.of(spy, nested), lock.packagesFor(LINUX_X64));
    }

    @Test
    void aPackageOfAnotherPlatformIsLeftOut() throws IOException {
        NpmLock lock = lock("""
            "node_modules/everywhere": {%1$s},
            "node_modules/mac": {%1$s, "os": ["darwin"]},
            "node_modules/mac-arm64": {%1$s, "os": ["darwin"], "cpu": ["arm64"]},
            "node_modules/linux-x64-gnu": {%1$s, "os": ["linux"], "cpu": ["x64"], "libc": ["glibc"]},
            "node_modules/linux-x64-musl": {%1$s, "os": ["linux"], "cpu": ["x64"], "libc": ["musl"]},
            "node_modules/linux-arm64-gnu": {%1$s, "os": ["linux"], "cpu": ["arm64"], "libc": ["glibc"]},
            "node_modules/wasm": {%1$s, "cpu": ["wasm32"]},
            "node_modules/not-windows": {%1$s, "os": ["!win32"]},
            "node_modules/unix": {%1$s, "os": ["darwin", "linux"]},
            "node_modules/windows": {%1$s, "os": "win32"}
            """.formatted(PINNED));

        assertEquals(List.of("everywhere", "linux-x64-gnu", "not-windows", "unix"), names(lock.packagesFor(LINUX_X64)));
        assertEquals(List.of("everywhere", "linux-x64-musl", "not-windows", "unix"), names(lock.packagesFor(ALPINE_X64)));
        assertEquals(List.of("everywhere", "mac", "mac-arm64", "not-windows", "unix"), names(lock.packagesFor(MAC_ARM64)));
        assertEquals(List.of("everywhere", "windows"), names(lock.packagesFor(WINDOWS_X64)));
    }

    @Test
    void theProjectItsLinksAndBundledPackagesAreNoDownloads() throws IOException {
        NpmLock lock = lock("""
            "node_modules/linked": {"resolved": "packages/linked", "link": true},
            "packages/linked": {"version": "1.0.0"},
            "node_modules/outer/node_modules/bundled": {"version": "1.0.0", "inBundle": true},
            "node_modules/outer": {%s}
            """.formatted(PINNED));

        assertEquals(List.of("outer"), names(lock.packages()));
    }

    @Test
    void aPackageWithoutAHashIsRefused() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> lock("""
            "node_modules/unpinned": {"version": "1.0.0", "resolved": "https://registry.npmjs.org/unpinned/-/unpinned-1.0.0.tgz"}
            """));
        assertTrue(failure.getMessage().contains("pins no tarball and hash for node_modules/unpinned"), failure.getMessage());
    }

    @Test
    void aPackageOutsideNodeModulesIsRefused() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> lock("""
            "node_modules/../../escape": {%s}
            """.formatted(PINNED)));
        assertTrue(failure.getMessage().contains("outside node_modules"), failure.getMessage());
    }

    @Test
    void aPackageNamedWithABackslashOrAnEmptySegmentIsRefused() {
        for (String path : List.of("node_modules/x\\\\..\\\\escape", "node_modules//x", "node_modules/./x")) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> lock("""
                "%s": {%s}
                """.formatted(path, PINNED)));
            assertTrue(failure.getMessage().contains("outside node_modules"), failure.getMessage());
        }
    }

    @Test
    void aVersionThatIsNoneIsRefused() {
        // the version is part of the name of the file a tarball is kept in
        for (String version : List.of("1.0.0/../../escape", "1.0.0\\\\..", "..", "")) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> lock("""
                "node_modules/x": {"version": "%s", "resolved": "https://registry.npmjs.org/x/-/x-1.0.0.tgz", "integrity": "sha512-AAAA"}
                """.formatted(version)));
            assertTrue(failure.getMessage().contains("at a version that is none"), failure.getMessage());
        }
    }

    @Test
    void aLockOfTheFirstVersionIsRefused() throws IOException {
        Path file = directory.resolve("package-lock.json");
        Files.writeString(file, "{\"lockfileVersion\": 1, \"dependencies\": {}}");
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> NpmLock.read(file.toFile()));
        assertTrue(failure.getMessage().contains("lockfileVersion 2 or 3"), failure.getMessage());
    }

    @Test
    void theCompilerIsThePackageOfThePlatform() throws IOException {
        NpmLock lock = lock("""
            "node_modules/@typescript/typescript-linux-x64": {%1$s, "os": ["linux"], "cpu": ["x64"]},
            "node_modules/@typescript/typescript-darwin-arm64": {%1$s, "os": ["darwin"], "cpu": ["arm64"]}
            """.formatted(PINNED));

        assertEquals("@typescript/typescript-linux-x64", lock.compilerFor(LINUX_X64).name());
        assertEquals("@typescript/typescript-linux-x64", lock.compilerFor(ALPINE_X64).name());
        assertEquals("@typescript/typescript-darwin-arm64", lock.compilerFor(MAC_ARM64).name());
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> lock.compilerFor(WINDOWS_X64));
        assertEquals("The lock has no TypeScript compiler for win32-x64: @typescript/typescript-win32-x64 is not among "
            + "[@typescript/typescript-linux-x64, @typescript/typescript-darwin-arm64]", failure.getMessage());
    }

    @Test
    void aPackageWithoutAVersionIsRefused() {
        for (String version : List.of("", "\"version\": null, ", "\"version\": 1, ")) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> lock("""
                "node_modules/x": {%s"resolved": "https://registry.npmjs.org/x/-/x-1.0.0.tgz", "integrity": "sha512-AAAA"}
                """.formatted(version)));
            assertTrue(failure.getMessage().contains("pins no version for node_modules/x"), failure.getMessage());
        }
    }

    @Test
    void theLockOfTheRepositoryPinsTheToolsForThePlatformsOfItsWorkflow() {
        NpmLock lock = NpmLock.read(new File(System.getProperty("micronaut.typescript.test.lock")));

        List<NpmPlatform> platforms = List.of(LINUX_X64, MAC_ARM64, LINUX_ARM64, WINDOWS_X64);
        for (NpmPlatform platform : platforms) {
            List<NpmLock.Package> packages = lock.packagesFor(platform);
            assertTrue(packages.contains(lock.compilerFor(platform)), platform.toString());
            // esbuild, which bundles React for the tests that render a page
            assertTrue(names(packages).contains(NpmLock.ESBUILD_PREFIX + platform.os() + "-" + platform.cpu()), platform.toString());
            assertTrue(platform.esbuildExecutable().startsWith(NpmLock.ESBUILD_PREFIX + platform.os() + "-" + platform.cpu() + "/"), platform.toString());
            for (String name : List.of("vitest", "react", "react-dom", "web-streams-polyfill")) {
                assertTrue(names(packages).contains(name), platform + ": " + name);
            }
            for (NpmLock.Package pkg : packages) {
                assertTrue(pkg.integrity().startsWith("sha512-"), pkg.path());
                assertTrue(pkg.resolved().startsWith(NpmLock.REGISTRY), pkg.path());
            }
            // one compiler and one esbuild, and no binary of another platform
            assertEquals(1, names(packages).stream().filter(name -> name.startsWith(NpmLock.COMPILER_PREFIX)).count());
            assertEquals(1, names(packages).stream().filter(name -> name.startsWith(NpmLock.ESBUILD_PREFIX)).count());
            for (NpmPlatform other : platforms) {
                if (!other.equals(platform)) {
                    String binary = other.os() + "-" + other.cpu();
                    assertFalse(names(packages).stream().anyMatch(name -> name.endsWith("-" + binary) || name.endsWith("/" + binary)), platform + ": " + names(packages));
                }
            }
            assertFalse(names(packages).stream().anyMatch(name -> name.contains("musl") || name.contains("wasm32")), names(packages).toString());
        }
    }

    private NpmLock lock(String entries) throws IOException {
        Path file = directory.resolve("package-lock.json");
        Files.writeString(file, "{\"lockfileVersion\": 3, \"packages\": {\"\": {\"name\": \"test\"}, " + entries + "}}");
        return NpmLock.read(file.toFile());
    }

    private static List<String> names(List<NpmLock.Package> packages) {
        return packages.stream().map(NpmLock.Package::name).toList();
    }
}
