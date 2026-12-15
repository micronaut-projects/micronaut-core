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
package io.micronaut.context.python;

import org.graalvm.polyglot.Context;
import org.jspecify.annotations.Nullable;

/**
 * Allows native access from code rather than configuration, as an application customizer may.
 */
public final class NativeAccessGraalPyContextCustomizer implements GraalPyContextCustomizer {

    static volatile boolean enabled;
    /** When set, native access is allowed to every context built on another thread than this one. */
    static volatile @Nullable Thread allExcept;

    @Override
    public void customize(Context.Builder builder) {
        Thread except = allExcept;
        if (enabled || except != null && Thread.currentThread() != except) {
            builder.allowNativeAccess(true);
        }
    }
}
