/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.inject.test;

import io.vertx.core.VertxOptions;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

/**
 * A bean that can be extended and replaced, with members that refer to a class missing from the classpath of the tests.
 */
@Singleton
public class ReplaceableBeanWithExternalClass {

    @Nullable
    protected VertxOptions options;

    private boolean injected;

    @Inject
    public final void inject() {
        injected = true;
    }

    public final boolean isInjected() {
        return injected;
    }

    @Nullable
    public final VertxOptions create(String name) {
        return null;
    }

    protected void configure(VertxOptions options) {
        // only the signature matters, the missing parameter type prevents a call
    }
}
