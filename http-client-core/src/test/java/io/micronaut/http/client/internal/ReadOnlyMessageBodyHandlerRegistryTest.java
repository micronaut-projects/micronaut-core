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

import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.Headers;
import io.micronaut.core.type.MutableHeaders;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyReader;
import io.micronaut.http.body.MessageBodyWriter;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReadOnlyMessageBodyHandlerRegistryTest {

    private static final List<MediaType> TEXT = List.of(MediaType.TEXT_PLAIN_TYPE);

    @Test
    void looksHandlersUpInTheDelegate() {
        var delegate = new RecordingRegistry();
        var registry = new ReadOnlyMessageBodyHandlerRegistry(delegate);

        assertSame(RecordingRegistry.READER, registry.findReader(Argument.STRING, TEXT).orElseThrow(), "reader");
        assertSame(RecordingRegistry.WRITER, registry.findWriter(Argument.STRING, TEXT).orElseThrow(), "writer");
        assertTrue(registry.findReader(Argument.INT, TEXT).isEmpty(), "no reader the delegate lacks");
        assertTrue(registry.findWriter(Argument.INT, TEXT).isEmpty(), "no writer the delegate lacks");
        assertEquals(List.of("reader String [text/plain]", "writer String [text/plain]", "reader int [text/plain]", "writer int [text/plain]"),
            delegate.lookups, "every lookup reaches the delegate with its arguments");
    }

    @Test
    void exposesNeitherTheDelegateNorAWayToAddHandlers() {
        var registry = new ReadOnlyMessageBodyHandlerRegistry(new RecordingRegistry());

        List<String> publicMethods = Arrays.stream(ReadOnlyMessageBodyHandlerRegistry.class.getDeclaredMethods())
            .filter(m -> Modifier.isPublic(m.getModifiers()))
            .map(Method::getName)
            .distinct()
            .sorted()
            .toList();
        assertEquals(List.of("findReader", "findWriter", "toString"), publicMethods, "public methods");
        assertFalse(registry.toString().contains("RecordingRegistry"), registry.toString());
        assertThrows(NullPointerException.class, () -> new ReadOnlyMessageBodyHandlerRegistry(null), "a delegate is required");
    }

    private static final class RecordingRegistry implements MessageBodyHandlerRegistry {
        static final MessageBodyReader<String> READER = new MessageBodyReader<>() {
            @Override
            public String read(Argument<String> type, MediaType mediaType, Headers httpHeaders, InputStream inputStream) {
                return "";
            }
        };
        static final MessageBodyWriter<String> WRITER = new MessageBodyWriter<>() {
            @Override
            public void writeTo(Argument<String> type, MediaType mediaType, String object, MutableHeaders outgoingHeaders, OutputStream outputStream) {
            }
        };
        final List<String> lookups = new ArrayList<>();

        @SuppressWarnings("unchecked")
        @Override
        public <T> Optional<MessageBodyReader<T>> findReader(Argument<T> type, @Nullable List<MediaType> mediaType) {
            lookups.add("reader " + type.getTypeName().replace("java.lang.", "") + " " + mediaType);
            return type.getType() == String.class ? Optional.of((MessageBodyReader<T>) READER) : Optional.empty();
        }

        @SuppressWarnings("unchecked")
        @Override
        public <T> Optional<MessageBodyWriter<T>> findWriter(Argument<T> type, List<MediaType> mediaType) {
            lookups.add("writer " + type.getTypeName().replace("java.lang.", "") + " " + mediaType);
            return type.getType() == String.class ? Optional.of((MessageBodyWriter<T>) WRITER) : Optional.empty();
        }
    }
}
