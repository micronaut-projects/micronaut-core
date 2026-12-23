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

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs the task in a build of its own, against a registry on this machine.
 */
class ProvisionTypeScriptToolsTest {

    private static final String TASK = ":provisionTypeScriptTools";
    private static final String LINUX = "\"os\": [\"linux\"]";
    private static final String X64 = "\"cpu\": [\"x64\"]";
    private static final String COMPILER = "node_modules/@typescript/typescript-linux-x64";

    @TempDir
    Path project;

    private LocalRegistry registry;
    private Path nodeModules;
    private Path tarballs;
    private String chai;
    private byte[] chaiTarball;

    @BeforeEach
    void setUp() throws IOException {
        registry = new LocalRegistry();
        nodeModules = project.resolve("build/typescript-tools/node_modules");
        tarballs = project.resolve("build/typescript-tools/tarballs");
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'provisioning'\n");
        Files.writeString(project.resolve("build.gradle"), """
            plugins {
                id 'io.micronaut.build.internal.typescript-tools'
            }
            tasks.named('provisionTypeScriptTools') {
                os = providers.gradleProperty('os').orElse('linux')
                cpu = providers.gradleProperty('cpu').orElse('x64')
                libc.convention(providers.gradleProperty('libc'))
            }
            """);

        registry.publish(COMPILER, "7.1.0-beta", LocalRegistry.tarball(files(
            "package/lib/tsc*", "#!/bin/sh\necho compiled\n",
            "package/package.json", "{\"name\": \"@typescript/typescript-linux-x64\"}"
        )), LINUX, X64);
        // a compiler and binaries of other platforms, which the registry does not have
        registry.pin("node_modules/@typescript/typescript-darwin-arm64", "7.1.0-beta", LocalRegistry.integrity(new byte[] {1}),
            "\"os\": [\"darwin\"]", "\"cpu\": [\"arm64\"]");
        registry.pin("node_modules/@rolldown/binding-linux-x64-musl", "1.2.19", LocalRegistry.integrity(new byte[] {2}),
            LINUX, X64, "\"libc\": [\"musl\"]");
        registry.pin("node_modules/fsevents", "2.3.3", LocalRegistry.integrity(new byte[] {3}), "\"os\": [\"darwin\"]");
        // the first directory of a tarball is not always "package"
        chaiTarball = LocalRegistry.tarball(files(
            "chai-6.3.0/package.json", "{\"name\": \"chai\"}",
            "chai-6.3.0/lib/chai/assert.js", "export const assert = 1;\n"
        ));
        chai = registry.publish("node_modules/chai", "6.3.0", chaiTarball);
        registry.publish("node_modules/chai/node_modules/@types/deep-eql", "4.0.2", LocalRegistry.tarball(files(
            "package/index.d.ts", "export {};\n"
        )));
        registry.publish("node_modules/@rolldown/binding-linux-x64-gnu", "1.2.19", LocalRegistry.tarball(files(
            "package/binding.node", "binary"
        )), LINUX, X64, "\"libc\": [\"glibc\"]");
        writeLock();
    }

    @AfterEach
    void tearDown() {
        registry.close();
    }

    @Test
    void thePackagesOfThePlatformAreDownloadedCheckedAndUnpackedAsNodeModules() throws IOException {
        BuildResult result = runner().build();

        assertEquals(TaskOutcome.SUCCESS, result.task(TASK).getOutcome());
        assertEquals(List.of(
            "@rolldown/binding-linux-x64-gnu/binding.node",
            "@typescript/typescript-linux-x64/lib/tsc",
            "@typescript/typescript-linux-x64/package.json",
            "chai/lib/chai/assert.js",
            "chai/node_modules/@types/deep-eql/index.d.ts",
            "chai/package.json"
        ), filesBelow(nodeModules));
        assertEquals("export const assert = 1;\n", Files.readString(nodeModules.resolve("chai/lib/chai/assert.js")));
        if (!File.separator.equals("\\")) {
            assertTrue(Files.isExecutable(nodeModules.resolve("@typescript/typescript-linux-x64/lib/tsc")));
            assertFalse(Files.isExecutable(nodeModules.resolve("chai/package.json")));
        }
        assertEquals(4, registry.requests().size(), registry.requests().toString());
        assertTrue(result.getOutput().contains("Provisioned the TypeScript compiler and 3 npm packages for linux-x64 (glibc)"), result.getOutput());
    }

    @Test
    void theTaskIsUpToDateWhileTheLockIsUnchangedAndALockThatChangesDownloadsWhatItChanged() throws IOException {
        runner().build();
        registry.requests().clear();

        assertEquals(TaskOutcome.UP_TO_DATE, runner().build().task(TASK).getOutcome());
        assertEquals(List.of(), registry.requests());

        registry.unpin("node_modules/chai/node_modules/@types/deep-eql");
        String added = registry.publish("node_modules/obug", "3.0.0", LocalRegistry.tarball(files("package/index.js", "export {};\n")));
        writeLock();

        assertEquals(TaskOutcome.SUCCESS, runner().build().task(TASK).getOutcome());
        assertEquals(List.of(added), registry.requests());
        assertTrue(Files.exists(nodeModules.resolve("obug/index.js")));
        assertTrue(Files.exists(nodeModules.resolve("chai/package.json")));
        assertFalse(Files.exists(nodeModules.resolve("chai/node_modules")));
    }

    @Test
    void aTarballWithAnotherHashThanThePinnedOneIsRefusedAndNothingIsUnpacked() throws IOException {
        byte[] tampered = chaiTarball.clone();
        tampered[tampered.length / 2] ^= 1;
        registry.serve(chai, tampered);

        BuildResult result = runner().buildAndFail();

        assertEquals(TaskOutcome.FAILED, result.task(TASK).getOutcome());
        assertTrue(result.getOutput().contains("Refusing chai 6.3.0 from " + registry.address() + "chai/-/chai-6.3.0.tgz: its hash is "
            + LocalRegistry.integrity(tampered)), result.getOutput());
        assertTrue(result.getOutput().contains("pins " + LocalRegistry.integrity(chaiTarball)), result.getOutput());
        assertEquals(List.of(), filesBelow(nodeModules), "nothing is unpacked");
        try (Stream<Path> kept = Files.list(tarballs)) {
            assertFalse(kept.anyMatch(file -> file.getFileName().toString().startsWith("chai")), "the refused tarball is not kept");
        }

        // the registry serves the pinned tarball again
        registry.serve(chai, chaiTarball);
        assertEquals(TaskOutcome.SUCCESS, runner().build().task(TASK).getOutcome());
        assertTrue(Files.exists(nodeModules.resolve("chai/package.json")));
    }

    @Test
    void aTarballThatWasChangedWhereItIsKeptIsDownloadedAgain() throws IOException {
        runner().build();
        registry.requests().clear();
        Files.writeString(tarballs.resolve("chai-6.3.0.tgz"), "not the tarball");
        deleteRecursively(nodeModules);

        assertEquals(TaskOutcome.SUCCESS, runner().build().task(TASK).getOutcome());
        assertEquals(List.of(chai), registry.requests());
        assertEquals("export const assert = 1;\n", Files.readString(nodeModules.resolve("chai/lib/chai/assert.js")));
    }

    @Test
    void anOfflineBuildFailsWhereTheToolsAreNotThereAndRunsWhereTheTarballsAre() throws IOException {
        BuildResult refused = runner("--offline").buildAndFail();

        assertEquals(TaskOutcome.FAILED, refused.task(TASK).getOutcome());
        assertTrue(refused.getOutput().contains("Gradle is offline, and the TypeScript tools are not provisioned yet: 4 of the 4 packages"), refused.getOutput());
        assertTrue(refused.getOutput().contains("Run :provisionTypeScriptTools once without --offline."), refused.getOutput());
        assertEquals(List.of(), registry.requests());
        assertEquals(List.of(), filesBelow(nodeModules));

        runner().build();
        registry.requests().clear();
        assertEquals(TaskOutcome.UP_TO_DATE, runner("--offline").build().task(TASK).getOutcome());
        deleteRecursively(nodeModules);
        assertEquals(TaskOutcome.SUCCESS, runner("--offline").build().task(TASK).getOutcome());
        assertEquals(List.of(), registry.requests());
        assertTrue(Files.exists(nodeModules.resolve("@typescript/typescript-linux-x64/lib/tsc")));
    }

    @Test
    void aRegistryThatDoesNotHaveAPackageFailsTheTask() throws IOException {
        registry.pin("node_modules/missing", "1.0.0", LocalRegistry.integrity(new byte[] {4}));
        writeLockUnchecked();

        BuildResult result = runner().buildAndFail();

        assertTrue(result.getOutput().contains("Could not download missing 1.0.0 from " + registry.address() + "missing/-/missing-1.0.0.tgz"), result.getOutput());
        assertTrue(result.getOutput().contains("HTTP status 404"), result.getOutput());
        assertEquals(List.of(), filesBelow(nodeModules));
        // a status that says the tarball is not there is not asked for again
        assertEquals(1, registry.requests().stream().filter(request -> request.endsWith("/missing-1.0.0.tgz")).count(), registry.requests().toString());
    }

    @Test
    void aTarballIsDownloadedOverHttpsOrFromThisMachineAlone() throws IOException {
        Path secret = project.resolve("secret.tgz");
        Files.write(secret, new byte[] {5});
        registry.pinAt("node_modules/local", "1.0.0", secret.toUri().toString(), LocalRegistry.integrity(new byte[] {5}));
        writeLock();

        BuildResult refused = runner().buildAndFail();

        assertTrue(refused.getOutput().contains("Refusing to download local 1.0.0 from " + secret.toUri()), refused.getOutput());
        assertEquals(List.of(), filesBelow(nodeModules));

        registry.pinAt("node_modules/local", "1.0.0", "http://registry.example/local/-/local-1.0.0.tgz", LocalRegistry.integrity(new byte[] {5}));
        writeLock();
        refused = runner().buildAndFail();
        assertTrue(refused.getOutput().contains("Refusing to download local 1.0.0 from http://registry.example/"), refused.getOutput());
    }

    @Test
    void aRedirectIsFollowedUnderTheSameRule() throws IOException {
        registry.serve("/moved.tgz", chaiTarball);
        registry.redirect(chai, "/moved.tgz");

        runner().build();

        assertEquals("export const assert = 1;\n", Files.readString(nodeModules.resolve("chai/lib/chai/assert.js")));
        assertTrue(registry.requests().contains("/moved.tgz"), registry.requests().toString());

        // the address has a query alone, which keeps the path
        deleteRecursively(nodeModules);
        deleteRecursively(tarballs);
        registry.redirect(chai, "?mirror=2");

        runner().build();

        assertEquals("export const assert = 1;\n", Files.readString(nodeModules.resolve("chai/lib/chai/assert.js")));
        assertTrue(registry.requests().contains(chai + "?mirror=2"), registry.requests().toString());

        for (Map.Entry<String, String> refused : Map.of(
            "http://registry.example/chai.tgz", "Refusing to download chai 6.3.0 from http://registry.example/chai.tgz",
            chai, "more than 5 redirects"
        ).entrySet()) {
            deleteRecursively(nodeModules);
            deleteRecursively(tarballs);
            registry.redirect(chai, refused.getKey());

            BuildResult result = runner().buildAndFail();

            assertTrue(result.getOutput().contains(refused.getValue()), result.getOutput());
            assertEquals(List.of(), filesBelow(nodeModules));
            assertTrue(filesBelow(tarballs).stream().noneMatch(file -> file.endsWith(".part")), filesBelow(tarballs).toString());
        }
    }

    @Test
    void aPlatformTheLockHasNoCompilerForFailsTheTask() {
        BuildResult result = runner("-Pos=win32", "-Pcpu=x64").buildAndFail();

        assertTrue(result.getOutput().contains("The lock has no TypeScript compiler for win32-x64: @typescript/typescript-win32-x64 is not among "
            + "[@typescript/typescript-linux-x64, @typescript/typescript-darwin-arm64]"), result.getOutput());
        assertEquals(List.of(), registry.requests());
    }

    @Test
    void theCompilerOfTheRepositoryLockIsUnpackedAndRunsAndATamperedCopyIsRefused() throws IOException, InterruptedException {
        String named = System.getProperty("micronaut.typescript.test.compiler-tarball");
        assumeTrue(named != null, "-Pmicronaut.typescript.test.compiler-tarball names no tarball");
        byte[] tarball = Files.readAllBytes(Path.of(named));
        NpmLock.Package compiler = CompilerTarball.pinnedBy(Path.of(named), new File(System.getProperty("micronaut.typescript.test.lock")));
        NpmPlatform platform = new NpmPlatform(compiler.os().get(0), compiler.cpu().get(0), null);
        // pinned as the lock of the repository pins it, and served under the path of the public registry
        String served = registry.pin(compiler.path(), compiler.version(), compiler.integrity(),
            "\"os\": [\"" + platform.os() + "\"]", "\"cpu\": [\"" + platform.cpu() + "\"]");
        assertEquals(compiler.resolved(), NpmLock.REGISTRY + served.substring(1));
        registry.unpin("node_modules/fsevents");
        writeLock();
        String[] arguments = {"-Pos=" + platform.os(), "-Pcpu=" + platform.cpu()};

        byte[] tampered = tarball.clone();
        tampered[tampered.length / 2] ^= 1;
        registry.serve(served, tampered);
        BuildResult refused = runner(arguments).buildAndFail();
        assertTrue(refused.getOutput().contains("Refusing " + compiler.name() + " " + compiler.version()), refused.getOutput());
        assertTrue(refused.getOutput().contains("pins " + compiler.integrity()), refused.getOutput());
        assertEquals(List.of(), filesBelow(nodeModules));

        registry.serve(served, tarball);
        assertEquals(TaskOutcome.SUCCESS, runner(arguments).build().task(TASK).getOutcome());
        Path tsc = nodeModules.resolve(platform.compilerExecutable());
        assertTrue(Files.isRegularFile(tsc), tsc.toString());
        assertTrue(Files.exists(nodeModules.resolve(compiler.name()).resolve("package.json")));
        assertTrue(Files.exists(nodeModules.resolve("chai/package.json")));
        NpmPlatform host = NpmPlatform.host();
        if (host.os().equals(platform.os()) && host.cpu().equals(platform.cpu())) {
            assertTrue(Files.isExecutable(tsc), tsc.toString());
            Process process = new ProcessBuilder(tsc.toString(), "--version").redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.waitFor(), output);
            assertEquals("Version " + compiler.version(), output.trim());
        }
    }

    private GradleRunner runner(String... arguments) {
        List<String> all = new ArrayList<>(List.of("provisionTypeScriptTools", "-Pmicronaut.typescript.registry=" + registry.address()));
        all.addAll(List.of(arguments));
        if (all.stream().noneMatch(argument -> argument.startsWith("-Pos="))) {
            all.add("-Plibc=glibc");
        }
        return GradleRunner.create()
            .withProjectDir(project.toFile())
            .withTestKitDir(new File(System.getProperty("micronaut.typescript.test.testkit")))
            .withPluginClasspath()
            .withArguments(all);
    }

    private void writeLock() throws IOException {
        registry.writeLock(project.resolve(TypeScriptTools.LOCK_FILE));
    }

    private void writeLockUnchecked() {
        try {
            writeLock();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, String> files(String... pathsAndContents) {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < pathsAndContents.length; i += 2) {
            files.put(pathsAndContents[i], pathsAndContents[i + 1]);
        }
        return files;
    }

    private static List<String> filesBelow(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(Files::isRegularFile)
                .map(file -> directory.relativize(file).toString().replace(File.separatorChar, '/'))
                .sorted()
                .toList();
        }
    }

    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }
}
