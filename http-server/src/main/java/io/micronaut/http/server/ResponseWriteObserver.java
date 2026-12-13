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
package io.micronaut.http.server;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Implemented by a server request that tells when its response was written, also for a request
 * that switches protocols.
 *
 * @since 5.4.0
 */
@Internal
public interface ResponseWriteObserver {
    /**
     * Run a callback once the response to this request is written, like
     * {@link io.micronaut.http.ServerHttpRequest#whenResponseCompleted}, except for a request
     * that switches protocols, e.g. a WebSocket upgrade: the callback runs once the response
     * switching the protocols is written, not when the new protocol ends. A rejected upgrade is
     * answered like any other request.
     *
     * @param callback The callback, given the failure of the response, if any
     * @return {@code false} if the server does not support this, or the final write of the
     * response was already issued, so the callback will not run
     */
    boolean whenResponseWritten(Consumer<@Nullable Throwable> callback);
}
