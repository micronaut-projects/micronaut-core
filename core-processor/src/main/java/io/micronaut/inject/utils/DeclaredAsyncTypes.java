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
package io.micronaut.inject.utils;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.ast.ClassElement;

/**
 * Tells the asynchronous types that a {@link io.micronaut.core.type.TypeInformationProvider}
 * declares at compile time.
 *
 * @since 5.4.0
 */
@Internal
public final class DeclaredAsyncTypes {

    private DeclaredAsyncTypes() {
    }

    /**
     * Whether a type is declared to be asynchronous. The providers are those on the classpath of
     * the compiler plugin or annotation processor, so the module that has the type and its
     * provider has to be there too. A type that is not there, such as one that is compiled, has no
     * class to ask the providers about. It is asynchronous if one of its supertypes is, as a
     * provider has to accept the subtypes of its type.
     *
     * @param type The type
     * @return Whether it is asynchronous
     */
    public static boolean contains(ClassElement type) {
        if (type.isPrimitive() || type.isArray()) {
            return false;
        }
        try {
            Class<?> loaded = Class.forName(type.getName(), false, DeclaredAsyncTypes.class.getClassLoader());
            return Argument.of(loaded).isAsync();
        } catch (ClassNotFoundException | LinkageError e) {
            return type.getSuperType().filter(DeclaredAsyncTypes::contains).isPresent()
                || type.getInterfaces().stream().anyMatch(DeclaredAsyncTypes::contains);
        }
    }
}
