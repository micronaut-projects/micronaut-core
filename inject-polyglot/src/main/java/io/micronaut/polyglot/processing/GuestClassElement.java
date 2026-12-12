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
package io.micronaut.polyglot.processing;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;

/**
 * The element of a class declared in a guest language such as Python or TypeScript, for which a Java type is
 * generated. It marks the types {@link JavaSignatures} asks the language about; every other type is a Java type.
 */
@Internal
@Experimental
public interface GuestClassElement extends ClassElement {

    /**
     * The name Java source refers to the generated type by. By default the canonical name: the member type of an
     * enclosing generated type is referenced as {@code Outer.Inner}, while a nested guest class generated as a
     * top-level type named {@code Outer$Inner} keeps that name.
     *
     * @return The name of the generated type in Java source
     */
    default String getJavaTypeName() {
        return getCanonicalName();
    }
}
