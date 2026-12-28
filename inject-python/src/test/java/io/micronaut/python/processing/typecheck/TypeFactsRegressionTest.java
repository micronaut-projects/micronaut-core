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
package io.micronaut.python.processing.typecheck;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TypeFactsRegressionTest {

    @Test
    void checksArrayAndPrimitiveAssignabilityAndCachesLookups() {
        Map<String, ClassElement> elements = Map.ofEntries(
            Map.entry("java.lang.String", ClassElement.of(String.class)),
            Map.entry("java.lang.CharSequence", ClassElement.of(CharSequence.class)),
            Map.entry("java.lang.Integer", ClassElement.of(Integer.class)),
            Map.entry("java.lang.Long", ClassElement.of(Long.class)),
            Map.entry("java.lang.Character", ClassElement.of(Character.class)),
            Map.entry("java.lang.Boolean", ClassElement.of(Boolean.class)),
            Map.entry("java.lang.Number", ClassElement.of(Number.class)),
            Map.entry("java.lang.Comparable", ClassElement.of(Comparable.class)),
            Map.entry("java.io.Serializable", ClassElement.of(java.io.Serializable.class))
        );
        AtomicInteger lookups = new AtomicInteger();
        VisitorContext context = (VisitorContext) Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {VisitorContext.class},
            (proxy, method, args) -> {
                if ("getClassElement".equals(method.getName()) && args.length == 1 && args[0] instanceof String name) {
                    lookups.incrementAndGet();
                    return Optional.ofNullable(elements.get(name));
                }
                if (method.getReturnType() == Optional.class) {
                    return Optional.empty();
                }
                return null;
            }
        );

        TypeFacts facts = new TypeFacts(context);

        assertTrue(facts.isAssignable("java.lang.String[]", "java.lang.CharSequence[]"));
        assertTrue(facts.isAssignable("java.lang.String[][]", "java.lang.CharSequence[][]"));
        assertTrue(facts.isAssignable("int[]", "java.lang.Object"));
        assertTrue(facts.isAssignable("int[]", "java.lang.Cloneable"));
        assertTrue(facts.isAssignable("int[]", "java.io.Serializable"));
        assertFalse(facts.isAssignable("int[]", "long[]"));
        assertFalse(facts.isAssignable("int[]", "java.lang.Object[]"));

        assertTrue(facts.isAssignable("char", "int"));
        assertTrue(facts.isAssignable("char", "double"));
        assertTrue(facts.isAssignable("char", "java.lang.Comparable"));
        assertFalse(facts.isAssignable("byte", "char"));
        assertFalse(facts.isAssignable("char", "short"));

        assertTrue(facts.isAssignable("int", "java.lang.Number"));
        assertTrue(facts.isAssignable("int", "java.lang.Comparable"));
        assertTrue(facts.isAssignable("int", "java.io.Serializable"));
        assertTrue(facts.isAssignable("boolean", "java.io.Serializable"));
        assertFalse(facts.isAssignable("int", "java.lang.String"));

        // an unresolved reference is unknown: never reported, a primitive parameter included
        assertTrue(facts.isAssignable("com.example.Unresolved", "int"));
        assertTrue(facts.isAssignable("com.example.Unresolved", "boolean"));
        assertTrue(facts.isAssignable("java.lang.Integer", "int"));
        assertFalse(facts.isAssignable("java.lang.String", "int"));
        assertFalse(facts.isAssignable("java.lang.Boolean", "int"));

        assertFalse(facts.isIntrospected("java.lang.String"));
        int beforeRepeat = lookups.get();
        assertFalse(facts.isIntrospected("java.lang.String"));
        assertEquals(beforeRepeat, lookups.get());
    }
}
