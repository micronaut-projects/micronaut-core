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
package io.micronaut.http.client.internal;

import io.micronaut.core.annotation.Internal;
import io.micronaut.json.JsonMapper;
import org.jspecify.annotations.Nullable;

/**
 * What the factories of isolated clients created outside an application share.
 *
 * @since 5.3.3
 */
@Internal
public final class IsolatedClientSupport {

    private IsolatedClientSupport() {
    }

    /**
     * @return The JSON mapper the classpath provides, or {@code null} without one: the isolated
     * clients then read and write no JSON
     */
    public static @Nullable JsonMapper defaultJsonMapper() {
        try {
            return JsonMapper.createDefault();
        } catch (IllegalStateException e) {
            return null;
        }
    }
}
