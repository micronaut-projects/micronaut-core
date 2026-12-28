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
package io.micronaut.test.introspection.provided;

import io.micronaut.core.annotation.Introspected;
import org.jspecify.annotations.Nullable;

/**
 * A type created by a builder of its own with a flag method that takes no parameters.
 */
@Introspected(builder = @Introspected.IntrospectionBuilder(builderClass = Tracer.Builder.class))
public final class Tracer {
    private final @Nullable String name;
    private final boolean tracing;

    private Tracer(@Nullable String name, boolean tracing) {
        this.name = name;
        this.tracing = tracing;
    }

    public @Nullable String getName() {
        return name;
    }

    public boolean isTracing() {
        return tracing;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * The builder.
     */
    public static final class Builder {
        private @Nullable String name;
        private boolean tracing;

        public Builder name(@Nullable String name) {
            this.name = name;
            return this;
        }

        public Builder enableTracing() {
            this.tracing = true;
            return this;
        }

        public Tracer build() {
            return new Tracer(name, tracing);
        }
    }
}
