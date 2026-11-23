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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A tarball of the TypeScript compiler that is on this machine, as the registry serves it.
 */
final class CompilerTarball {

    private CompilerTarball() {
    }

    /**
     * @param tarball The tarball
     * @param lockFile The lock of the repository
     * @return The compiler of the lock whose pinned hash is the hash of the tarball, computed apart from the code
     * under test
     */
    static NpmLock.Package pinnedBy(Path tarball, File lockFile) throws IOException {
        String integrity = LocalRegistry.integrity(Files.readAllBytes(tarball));
        return NpmLock.read(lockFile).packages().stream()
            .filter(pkg -> pkg.name().startsWith(NpmLock.COMPILER_PREFIX) && pkg.integrity().equals(integrity))
            .findFirst()
            .orElseThrow(() -> new AssertionError(lockFile + " pins no TypeScript compiler with the hash " + integrity + " of " + tarball));
    }
}
