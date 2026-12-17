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
package io.micronaut.core.beans;

import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.reflect.exception.InstantiationException;
import io.micronaut.core.type.Argument;
import io.micronaut.core.annotation.AnnotationMetadata;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProvidedArgumentsTest {

    @Test
    void anAbsentPrimitiveWithoutADefaultGetsTheZeroValueOfItsType() {
        assertEquals(false, ProvidedArguments.absentValue(Argument.of(boolean.class, "a")));
        assertEquals((char) 0, ProvidedArguments.absentValue(Argument.of(char.class, "a")));
        assertEquals((byte) 0, ProvidedArguments.absentValue(Argument.of(byte.class, "a")));
        assertEquals((short) 0, ProvidedArguments.absentValue(Argument.of(short.class, "a")));
        assertEquals(0, ProvidedArguments.absentValue(Argument.of(int.class, "a")));
        assertEquals(0L, ProvidedArguments.absentValue(Argument.of(long.class, "a")));
        assertEquals(0F, ProvidedArguments.absentValue(Argument.of(float.class, "a")));
        assertEquals(0D, ProvidedArguments.absentValue(Argument.of(double.class, "a")));
    }

    @Test
    void anAbsentReferenceOrNullablePrimitiveGetsNull() {
        assertNull(ProvidedArguments.absentValue(Argument.of(String.class, "a")));
        assertNull(ProvidedArguments.absentValue(Argument.of(Integer.class, "a")));
        assertNull(ProvidedArguments.absentValue(Argument.of(int.class, "a", nullable())));
    }

    @Test
    void allArgumentsProvidedReturnsTheArgumentsAsTheyAre() {
        Object[] arguments = {"Fred", 1};

        Object[] values = ProvidedArguments.withAbsentValues(arguments, new boolean[] {true, true},
            new Argument<?>[] {Argument.of(String.class, "name"), Argument.of(int.class, "age")});

        assertSame(arguments, values);
    }

    @Test
    void absentArgumentsAreReplacedInACopyOfTypeObjectArray() {
        String[] arguments = {"Fred", "ignored", "extra"};

        Object[] values = ProvidedArguments.withAbsentValues(arguments, new boolean[] {true, false, false},
            new Argument<?>[] {Argument.of(String.class, "name"), Argument.of(int.class, "age")});

        assertEquals(Object[].class, values.getClass());
        assertArrayEquals(new Object[] {"Fred", 0, null}, values);
        assertArrayEquals(new String[] {"Fred", "ignored", "extra"}, arguments);
    }

    @Test
    void flagsAndArgumentsMustMatchInLength() {
        ProvidedArguments.requireMatchingLengths(new Object[1], new boolean[1]);

        InstantiationException e = assertThrows(InstantiationException.class,
            () -> ProvidedArguments.requireMatchingLengths(new Object[2], new boolean[1]));
        assertEquals("Provided flag count [1] doesn't match argument count: 2", e.getMessage());
    }

    @Test
    void withNullFallsBackToANullValueForABuilderThatDoesNotOverrideIt() {
        RecordingBuilder builder = new RecordingBuilder();

        builder.withNull("name").withNull(1);

        assertEquals(List.of("name=null", "1:nickname=null"), builder.calls);
    }

    private static AnnotationMetadata nullable() {
        return new AnnotationMetadata() {
            @Override
            public boolean hasDeclaredStereotype(@Nullable String annotation) {
                return AnnotationUtil.NULLABLE.equals(annotation);
            }
        };
    }

    private static final class RecordingBuilder implements BeanIntrospection.Builder<Object> {
        private final List<String> calls = new ArrayList<>();
        private final Argument<?>[] arguments = {Argument.of(String.class, "name"), Argument.of(String.class, "nickname")};

        @Override
        public Argument<?>[] getBuilderArguments() {
            return arguments;
        }

        @Override
        public Argument<?>[] getBuildMethodArguments() {
            return Argument.ZERO_ARGUMENTS;
        }

        @Override
        public int indexOf(String name) {
            return name.equals("name") ? 0 : 1;
        }

        @Override
        public BeanIntrospection.Builder<Object> with(String name, @Nullable Object value) {
            calls.add(name + "=" + value);
            return this;
        }

        @Override
        public BeanIntrospection.Builder<Object> with(Object existing) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <A> BeanIntrospection.Builder<Object> with(int index, Argument<A> argument, @Nullable A value) {
            calls.add(index + ":" + argument.getName() + "=" + value);
            return this;
        }

        @Override
        public <A> BeanIntrospection.Builder<Object> convert(int index, ArgumentConversionContext<A> argument, @Nullable Object value, ConversionService conversionService) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object build() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object build(Object... params) {
            throw new UnsupportedOperationException();
        }
    }
}
