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
package io.micronaut.inject.beans;

import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.reflect.exception.InstantiationException;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Collections;

import static io.micronaut.core.beans.BeanIntrospection.FORCE_NULL;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link io.micronaut.core.beans.BeanIntrospection#FORCE_NULL} with an introspection that does not override
 * {@code instantiateProvidedInternal}, as those generated before it existed.
 */
class ProvidedArgumentsCompatibilityTest {

    @Test
    void aLegacyIntrospectionReceivesForceNullAsNull() {
        // as a Kotlin introspection generated before FORCE_NULL: port: Int = 8080, reported nullable, and null
        // means "take the default"
        LegacyIntrospection introspection = new LegacyIntrospection(nullable(Argument.of(int.class, "port")));
        Object[] arguments = {FORCE_NULL, FORCE_NULL};

        Holder forced = introspection.instantiate(true, arguments);
        Holder given = introspection.instantiate(true, new Object[] {"Fred", 9090});

        assertNull(forced.name);
        assertEquals(8080, forced.port);
        assertArrayEquals(new Object[] {FORCE_NULL, FORCE_NULL}, arguments);
        assertEquals("Fred", given.name);
        assertEquals(9090, given.port);
    }

    @Test
    void argumentsWithoutForceNullArePassedAsTheyAre() {
        LegacyIntrospection introspection = new LegacyIntrospection(nullable(Argument.of(int.class, "port")));
        Object[] arguments = {"Fred", null};

        introspection.instantiate(true, arguments);

        assertSame(arguments, introspection.received);
    }

    @Test
    void forceNullForANonNullParameterFailsWhenStrict() {
        LegacyIntrospection introspection = new LegacyIntrospection(Argument.of(int.class, "port"));

        InstantiationException e = assertThrows(InstantiationException.class, () -> introspection.instantiate(true, new Object[] {"Fred", FORCE_NULL}));
        Holder lenient = introspection.instantiate(false, new Object[] {"Fred", FORCE_NULL});

        assertEquals("Null argument specified for [port]. If this argument is allowed to be null annotate it with @Nullable", e.getMessage());
        assertEquals(8080, lenient.port);
        assertEquals("FORCE_NULL", FORCE_NULL.toString());
    }

    private static <T> Argument<T> nullable(Argument<T> argument) {
        MutableAnnotationMetadata metadata = new MutableAnnotationMetadata();
        metadata.addDeclaredAnnotation(AnnotationUtil.NULLABLE, Collections.emptyMap());
        return Argument.of(argument.getType(), argument.getName(), metadata);
    }

    private static final class Holder {
        private final @Nullable String name;
        private final int port;

        private Holder(@Nullable String name, int port) {
            this.name = name;
            this.port = port;
        }
    }

    /**
     * An introspection as generated before {@code instantiateProvidedInternal}: it overrides only
     * {@code instantiateInternal(Object[])}, where a null for a nullable primitive means its default.
     */
    private static final class LegacyIntrospection extends AbstractInitializableBeanIntrospection<Holder> {
        private Object @Nullable [] received;

        private LegacyIntrospection(Argument<?> port) {
            super(Holder.class, null, null, new Argument<?>[] {nullable(Argument.of(String.class, "name")), port}, null, null);
        }

        @Override
        protected boolean hasConstructor() {
            return true;
        }

        @Override
        protected Holder instantiateInternal(@Nullable Object @Nullable [] arguments) {
            received = arguments;
            Object port = arguments[1];
            return new Holder((String) arguments[0], port == null ? 8080 : (Integer) port);
        }

        @Override
        protected Method getTargetMethodByIndex(int index) {
            throw new UnsupportedOperationException();
        }
    }
}
