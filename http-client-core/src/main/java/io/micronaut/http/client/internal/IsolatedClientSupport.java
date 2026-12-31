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
import io.micronaut.json.JsonMapperSupplier;
import org.jspecify.annotations.Nullable;

import java.util.ServiceLoader;

/**
 * What the factories of isolated clients created outside an application share.
 *
 * @since 5.3.4
 */
@Internal
public final class IsolatedClientSupport {

    private IsolatedClientSupport() {
    }

    /**
     * @return The JSON mapper the classpath provides, or {@code null} without one: the isolated
     * clients then read and write no JSON
     * @throws IllegalStateException If the classpath provides a mapper that fails to initialize
     */
    public static @Nullable JsonMapper defaultJsonMapper() {
        // createDefault throws the same exception without a mapper and when the mapper fails:
        // only the absence of one means no JSON
        //noinspection Java9UndeclaredServiceUsage
        if (ServiceLoader.load(JsonMapperSupplier.class).stream().findAny().isEmpty()) {
            return null;
        }
        return JsonMapper.createDefault();
    }
}
