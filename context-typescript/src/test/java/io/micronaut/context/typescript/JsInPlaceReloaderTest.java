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
package io.micronaut.context.typescript;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What development mode patches in place, and what it starts the application again for.
 */
class JsInPlaceReloaderTest {

    private static final String MODULES = "META-INF/micronaut/typescript/modules/";

    // a run time that is there: whether a change can be patched is asked before it is used
    private final JsInPlaceReloader reloader = new JsInPlaceReloader(() -> null);

    @Test
    void aModuleOfTheApplicationIsPatchedInPlace() {
        assertTrue(reloader.canReload(Set.of(MODULES + "hello/hello.js", MODULES + "hello/hello.js.lines"), Set.of()));
        // a module of that name which is not the one at the top of the sources
        assertTrue(reloader.canReload(Set.of(MODULES + "hello/main.js"), Set.of()));
    }

    @Test
    void theMainModuleStartsTheApplicationAgain() {
        assertFalse(reloader.canReload(Set.of(MODULES + "main.js"), Set.of()));
        assertFalse(reloader.canReload(Set.of(MODULES + "main.js", MODULES + "hello/hello.js"), Set.of()));
    }

    @Test
    void aChangeThatIsNoModuleOrThatRemovesOneIsNotPatched() {
        assertFalse(reloader.canReload(Set.of("application.json"), Set.of()));
        assertFalse(reloader.canReload(Set.of(MODULES + "hello/hello.js"), Set.of(MODULES + "hello/gone.js")));
        assertFalse(reloader.canReload(Set.of(), Set.of()));
    }
}
