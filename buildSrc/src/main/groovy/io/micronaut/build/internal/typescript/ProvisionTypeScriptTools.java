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

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ArchiveOperations;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.file.RelativePath;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.LocalState;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Installs the TypeScript compiler and the npm packages that a {@code package-lock.json} pins, without Node or npm.
 * The packages of the lock that are for this platform are downloaded from the addresses the lock gives, checked
 * against the SHA-512 hashes it gives, and unpacked into a {@code node_modules} directory laid out as npm lays it
 * out. A tarball whose hash is not the pinned one is refused, and nothing of it is unpacked.
 *
 * <p>The task is up to date while the lock is unchanged. Tarballs are kept, so a lock that changes downloads only
 * what it changed, and a build that is offline runs where every tarball is already there.</p>
 */
@DisableCachingByDefault(because = "The tools are downloads, which the build cache is no place for")
public abstract class ProvisionTypeScriptTools extends DefaultTask {

    private static final int ATTEMPTS = 3;
    private static final int CONNECT_TIMEOUT = 30_000;
    private static final int READ_TIMEOUT = 120_000;

    /**
     * @return The {@code package-lock.json} that pins the packages
     */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getLockFile();

    /**
     * @return The operating system to install for, as npm names it
     */
    @Input
    public abstract Property<String> getOs();

    /**
     * @return The processor to install for, as npm names it
     */
    @Input
    public abstract Property<String> getCpu();

    /**
     * @return The C library to install for, on Linux
     */
    @Input
    @Optional
    public abstract Property<String> getLibc();

    /**
     * @return The address of the registry to download from. It is no input: what is installed is pinned by hash,
     * whichever registry serves it.
     */
    @Internal
    public abstract Property<String> getRegistry();

    /**
     * @return Whether the build may not use the network
     */
    @Internal
    public abstract Property<Boolean> getOffline();

    /**
     * @return Where the tarballs are kept
     */
    @LocalState
    public abstract DirectoryProperty getTarballs();

    /**
     * @return The {@code node_modules} directory that is written
     */
    @OutputDirectory
    public abstract DirectoryProperty getNodeModules();

    @Inject
    protected abstract FileSystemOperations getFiles();

    @Inject
    protected abstract ArchiveOperations getArchives();

    @TaskAction
    void provision() throws IOException {
        NpmPlatform platform = new NpmPlatform(getOs().get(), getCpu().get(), getLibc().getOrNull());
        File lockFile = getLockFile().get().getAsFile();
        NpmLock lock;
        List<NpmLock.Package> packages;
        try {
            lock = NpmLock.read(lockFile);
            lock.compilerFor(platform);
            packages = lock.packagesFor(platform);
        } catch (IllegalArgumentException e) {
            throw new GradleException(lockFile + ": " + e.getMessage(), e);
        }

        Path tarballs = getTarballs().get().getAsFile().toPath();
        Files.createDirectories(tarballs);
        // Every tarball is there and checked before the first is unpacked
        List<NpmLock.Package> missing = new ArrayList<>();
        for (NpmLock.Package pkg : packages) {
            Path tarball = tarballs.resolve(pkg.tarballName());
            if (!Files.isRegularFile(tarball) || !NpmIntegrity.matches(tarball, pkg.integrity())) {
                missing.add(pkg);
            }
        }
        if (!missing.isEmpty() && getOffline().getOrElse(false)) {
            throw new GradleException("Gradle is offline, and the TypeScript tools are not provisioned yet: "
                + missing.size() + " of the " + packages.size() + " packages that " + lockFile + " pins for " + platform
                + " are not in " + tarballs + ", such as " + missing.get(0).name() + " " + missing.get(0).version()
                + ". Run " + getPath() + " once without --offline.");
        }
        String registry = getRegistry().get();
        for (NpmLock.Package pkg : missing) {
            fetch(pkg, registry, tarballs);
        }

        File nodeModules = getNodeModules().get().getAsFile();
        getFiles().delete(spec -> spec.delete(nodeModules));
        for (NpmLock.Package pkg : packages) {
            unpack(tarballs.resolve(pkg.tarballName()).toFile(), new File(nodeModules, pkg.directory()));
        }
        getLogger().lifecycle("Provisioned the TypeScript compiler and {} npm packages for {} in {}",
            packages.size() - 1, platform, nodeModules);
    }

    private void fetch(NpmLock.Package pkg, String registry, Path tarballs) throws IOException {
        URI address = URI.create(pkg.resolvedFrom(registry));
        Path partial = tarballs.resolve(pkg.tarballName() + ".part");
        getLogger().info("Downloading {}", address);
        IOException failure = null;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                download(address, partial);
                failure = null;
                break;
            } catch (IOException e) {
                failure = e;
                getLogger().info("Attempt {} to download {} failed: {}", attempt, address, e.toString());
            }
        }
        if (failure != null) {
            Files.deleteIfExists(partial);
            throw new GradleException("Could not download " + pkg.name() + " " + pkg.version() + " from " + address
                + ": " + failure, failure);
        }
        if (!NpmIntegrity.matches(partial, pkg.integrity())) {
            String actual = NpmIntegrity.of(partial);
            Files.delete(partial);
            throw new GradleException("Refusing " + pkg.name() + " " + pkg.version() + " from " + address
                + ": its hash is " + actual + ", and " + getLockFile().get().getAsFile() + " pins " + pkg.integrity());
        }
        Files.move(partial, tarballs.resolve(pkg.tarballName()), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void download(URI address, Path target) throws IOException {
        URLConnection connection = address.toURL().openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT);
        connection.setReadTimeout(READ_TIMEOUT);
        if (connection instanceof HttpURLConnection http && http.getResponseCode() != HttpURLConnection.HTTP_OK) {
            throw new IOException("HTTP status " + http.getResponseCode());
        }
        try (InputStream in = connection.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // As npm unpacks a tarball: without the first directory of each path, which is "package" in most tarballs and
    // another name in some, and with files their owner can read and write whatever the tarball says.
    private void unpack(File tarball, File directory) {
        getFiles().copy(spec -> {
            spec.from(getArchives().tarTree(getArchives().gzip(tarball)));
            spec.into(directory);
            spec.setIncludeEmptyDirs(false);
            spec.dirPermissions(permissions -> permissions.unix("rwxr-xr-x"));
            spec.eachFile(file -> {
                String[] segments = file.getRelativePath().getSegments();
                if (segments.length < 2) {
                    file.exclude();
                    return;
                }
                file.setRelativePath(new RelativePath(true, Arrays.copyOfRange(segments, 1, segments.length)));
                int mode = file.getPermissions().toUnixNumeric() | 0644;
                file.permissions(permissions -> permissions.unix(mode));
            });
        });
    }
}
