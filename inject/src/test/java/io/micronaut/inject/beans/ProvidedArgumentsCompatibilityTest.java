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
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * {@link BeanIntrospection#instantiateProvided(boolean, Object[], boolean[])} with introspections that do not override
 * {@code instantiateProvidedInternal}, as those generated before it existed, and with arguments in an array of a
 * narrower component type.
 */
class ProvidedArgumentsCompatibilityTest {

    @Test
    void anOmittedDefaultedPrimitiveReachesALegacyIntrospectionAsNull() {
        // as a Kotlin introspection generated before instantiateProvided: port: Int = 8080, reported nullable,
        // and null means "take the default"
        LegacyIntrospection introspection = new LegacyIntrospection(nullable(Argument.of(int.class, "port")));

        Holder omitted = introspection.instantiateProvided(true, new Object[] {"Fred", null}, new boolean[] {true, false});
        Holder ignored = introspection.instantiateProvided(true, new Object[] {"Fred", 1}, new boolean[] {true, false});
        Holder given = introspection.instantiateProvided(true, new Object[] {"Fred", 9090}, new boolean[] {true, true});

        assertEquals(8080, omitted.port);
        assertEquals(8080, ignored.port);
        assertEquals(9090, given.port);
    }

    @Test
    void anOmittedPrimitiveWithoutADefaultReceivesZeroFromAnArrayOfANarrowerType() {
        LegacyIntrospection introspection = new LegacyIntrospection(Argument.of(int.class, "port"));

        Holder omitted = introspection.instantiateProvided(true, new String[] {"Fred", null}, new boolean[] {true, false});

        assertEquals("Fred", omitted.name);
        assertEquals(0, omitted.port);
        assertEquals(1, introspection.calls);
    }

    @Test
    void theDefaultMethodCopiesIntoAnObjectArray() {
        Argument<?>[] arguments = {Argument.of(String.class, "name"), Argument.of(int.class, "port"), nullable(Argument.of(int.class, "size"))};
        AtomicReference<Object[]> received = new AtomicReference<>();
        BeanIntrospection<Holder> introspection = proxy(arguments, received);

        introspection.instantiateProvided(true, new String[] {"Fred", null, null}, new boolean[] {true, false, false});

        assertArrayEquals(new Object[] {"Fred", 0, null}, received.get());
        assertEquals(Object[].class, received.get().getClass());
    }

    @Test
    void allArgumentsProvidedPassesTheArrayAsIs() {
        Argument<?>[] arguments = {Argument.of(String.class, "name"), Argument.of(int.class, "port")};
        AtomicReference<Object[]> received = new AtomicReference<>();
        BeanIntrospection<Holder> introspection = proxy(arguments, received);
        Object[] values = {"Fred", 1};

        introspection.instantiateProvided(true, values, new boolean[] {true, true});

        assertSame(values, received.get());
    }

    private static <T> Argument<T> nullable(Argument<T> argument) {
        MutableAnnotationMetadata metadata = new MutableAnnotationMetadata();
        metadata.addDeclaredAnnotation(AnnotationUtil.NULLABLE, Collections.emptyMap());
        return Argument.of(argument.getType(), argument.getName(), metadata);
    }

    @SuppressWarnings("unchecked")
    private static BeanIntrospection<Holder> proxy(Argument<?>[] arguments, AtomicReference<Object[]> received) {
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "instantiateProvided" -> InvocationHandler.invokeDefault(proxy, method, args);
            case "getConstructorArguments" -> arguments;
            case "instantiate" -> {
                received.set((Object[]) args[1]);
                yield new Holder("proxy", 0);
            }
            default -> throw new UnsupportedOperationException(method.getName());
        };
        return (BeanIntrospection<Holder>) Proxy.newProxyInstance(
            ProvidedArgumentsCompatibilityTest.class.getClassLoader(), new Class<?>[] {BeanIntrospection.class}, handler);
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
        private int calls;

        private LegacyIntrospection(Argument<?> port) {
            super(Holder.class, null, null, new Argument<?>[] {Argument.of(String.class, "name"), port}, null, null);
        }

        @Override
        protected boolean hasConstructor() {
            return true;
        }

        @Override
        protected Holder instantiateInternal(@Nullable Object @Nullable [] arguments) {
            calls++;
            Object port = arguments[1];
            return new Holder((String) arguments[0], port == null ? 8080 : (Integer) port);
        }

        @Override
        protected Method getTargetMethodByIndex(int index) {
            throw new UnsupportedOperationException();
        }
    }
}
