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
package io.micronaut.dev;

import io.micronaut.dev.loader.DevClassLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The classes of the parent tier initialized ahead of the first generation: Truffle's libgraal support only on HotSpot,
 * as a native development launcher cannot initialize it, and a class that fails to initialize, even with an
 * {@link InternalError}, leaves the launch to the generation that uses it.
 */
class ParentTierStaticsTest {

    private static final String LIB_GRAAL_OBJECT = "com.oracle.truffle.runtime.hotspot.libgraal.LibGraalObject";

    @TempDir
    Path project;

    @Test
    void libGraalIsInitializedAheadOnlyOnHotSpot() {
        assertTrue(GenerationMemory.parentTierStatics(false).contains(LIB_GRAAL_OBJECT));
        assertFalse(GenerationMemory.parentTierStatics(true).contains(LIB_GRAAL_OBJECT));
        assertTrue(GenerationMemory.parentTierStatics(true).contains("io.netty.util.internal.PlatformDependent"));
    }

    @Test
    void aClassThatFailsWithAnInternalErrorDoesNotEndTheLaunch() {
        List<String> statics = GenerationMemory.parentTierStatics(false);
        FailingLoader parentTier = new FailingLoader(Set.copyOf(statics));
        String hikari = System.getProperty("com.zaxxer.hikari.useWeakReferences");
        try {
            DevClassLoader loader = new DevClassLoader(parentTier, List.of(), project.resolve("generations"));
            new GenerationMemory(loader).initializeParentTierStatics();
        } finally {
            if (hikari == null) {
                System.clearProperty("com.zaxxer.hikari.useWeakReferences");
            } else {
                System.setProperty("com.zaxxer.hikari.useWeakReferences", hikari);
            }
        }
        assertEquals(Set.copyOf(statics), parentTier.attempted);
    }

    /**
     * A parent tier whose listed classes fail as a native image's {@code truffle-runtime} classes do.
     */
    private static final class FailingLoader extends ClassLoader {

        private final Set<String> failing;
        private final Set<String> attempted = ConcurrentHashMap.newKeySet();

        FailingLoader(Set<String> failing) {
            super(ParentTierStaticsTest.class.getClassLoader());
            this.failing = failing;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (failing.contains(name)) {
                attempted.add(name);
                throw new InternalError(new NoSuchMethodException("com.oracle.truffle.polyglot.JDKSupport.getModulesAccessor()"));
            }
            return super.loadClass(name, resolve);
        }
    }
}
