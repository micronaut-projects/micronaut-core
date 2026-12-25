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

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * An operating system, a processor and a C library, by the names npm gives them in the {@code os}, {@code cpu} and
 * {@code libc} fields of a package.
 *
 * @param os The operating system: {@code linux}, {@code darwin} or {@code win32}
 * @param cpu The processor: {@code x64} or {@code arm64}
 * @param libc The C library on Linux, {@code glibc} or {@code musl}, and {@code null} elsewhere
 */
public record NpmPlatform(String os, String cpu, String libc) {

    /**
     * @return The platform the build runs on
     */
    public static NpmPlatform host() {
        File[] musl = new File("/lib").listFiles((dir, name) -> name.startsWith("ld-musl-"));
        return of(System.getProperty("os.name"), System.getProperty("os.arch"), musl != null && musl.length > 0);
    }

    /**
     * @param osName The name of the operating system, as the {@code os.name} system property has it
     * @param osArch The processor, as the {@code os.arch} system property has it
     * @param musl Whether the C library of a Linux system is musl
     * @return The platform by npm's names
     */
    public static NpmPlatform of(String osName, String osArch, boolean musl) {
        String name = osName.toLowerCase(Locale.ROOT);
        String os;
        if (name.contains("linux")) {
            os = "linux";
        } else if (name.contains("mac") || name.contains("darwin")) {
            os = "darwin";
        } else if (name.contains("windows")) {
            os = "win32";
        } else {
            os = name.replace(' ', '-');
        }
        String arch = osArch.toLowerCase(Locale.ROOT);
        String cpu = switch (arch) {
            case "amd64", "x86_64" -> "x64";
            case "aarch64" -> "arm64";
            default -> arch;
        };
        return new NpmPlatform(os, cpu, os.equals("linux") ? (musl ? "musl" : "glibc") : null);
    }

    /**
     * Whether npm would install a package here.
     *
     * @param pkg The package
     * @return Whether the {@code os}, {@code cpu} and {@code libc} of the package allow this platform
     */
    public boolean runs(NpmLock.Package pkg) {
        if (!pkg.libc().isEmpty() && libc == null) {
            return false;
        }
        return allows(pkg.os(), os) && allows(pkg.cpu(), cpu) && allows(pkg.libc(), libc);
    }

    /**
     * @return The executable of the TypeScript compiler, relative to a {@code node_modules} directory
     */
    public String compilerExecutable() {
        return NpmLock.COMPILER_PREFIX + os + "-" + cpu + "/lib/" + (os.equals("win32") ? "tsc.exe" : "tsc");
    }

    /**
     * @return The executable of esbuild, relative to a {@code node_modules} directory: the package
     * {@code @esbuild/<os>-<cpu>} has it in {@code bin}, and at its root on Windows
     */
    public String esbuildExecutable() {
        return NpmLock.ESBUILD_PREFIX + os + "-" + cpu + (os.equals("win32") ? "/esbuild.exe" : "/bin/esbuild");
    }

    // As npm reads a list: none of the entries with a "!" may be the value, and one of the others must be, where
    // there are others.
    private static boolean allows(List<String> list, String value) {
        if (list.isEmpty() || list.equals(List.of("any"))) {
            return true;
        }
        boolean named = false;
        boolean onlyRefusals = true;
        for (String entry : list) {
            if (entry.startsWith("!")) {
                if (entry.substring(1).equals(value)) {
                    return false;
                }
            } else {
                onlyRefusals = false;
                named |= entry.equals(value);
            }
        }
        return named || onlyRefusals;
    }

    @Override
    public String toString() {
        return os + "-" + cpu + (libc == null ? "" : " (" + libc + ")");
    }
}
