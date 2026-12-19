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
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyReader;
import io.micronaut.http.body.MessageBodyWriter;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A view of a {@link MessageBodyHandlerRegistry} that only looks up handlers. Clients that share
 * one registry get this view, so that code holding one client cannot cast the registry it returns
 * back to a mutable type and add a handler that every other client would then use.
 *
 * @since 5.3.3
 */
@Internal
public final class ReadOnlyMessageBodyHandlerRegistry implements MessageBodyHandlerRegistry {

    private final MessageBodyHandlerRegistry delegate;

    /**
     * @param delegate The registry to look handlers up in
     */
    public ReadOnlyMessageBodyHandlerRegistry(MessageBodyHandlerRegistry delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public <T> Optional<MessageBodyReader<T>> findReader(Argument<T> type, @Nullable List<MediaType> mediaType) {
        return delegate.findReader(type, mediaType);
    }

    @Override
    public <T> Optional<MessageBodyWriter<T>> findWriter(Argument<T> type, List<MediaType> mediaType) {
        return delegate.findWriter(type, mediaType);
    }

    @Override
    public String toString() {
        return "ReadOnlyMessageBodyHandlerRegistry";
    }
}
