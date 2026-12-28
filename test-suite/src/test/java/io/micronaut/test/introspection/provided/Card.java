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
 * A type created by a builder of its own, whose properties are constructor arguments too, so that
 * {@code with(existing)} copies them.
 */
@Introspected(builder = @Introspected.IntrospectionBuilder(builderClass = Card.Builder.class))
public final class Card {
    private final String name;
    private final @Nullable String nickname;

    public Card(String name, @Nullable String nickname) {
        this.name = name;
        this.nickname = nickname;
    }

    public String getName() {
        return name;
    }

    public @Nullable String getNickname() {
        return nickname;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * The builder.
     */
    public static final class Builder {
        private String name = "anonymous";
        private @Nullable String nickname = "nick";

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Builder nickname(@Nullable String nickname) {
            this.nickname = nickname;
            return this;
        }

        public Card build() {
            return new Card(name, nickname);
        }
    }
}
