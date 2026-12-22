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
package io.micronaut.typescript.compiler;

import io.micronaut.core.annotation.Internal;

import javax.lang.model.SourceVersion;

/**
 * Which names of TypeScript Java can have too. Both allow some characters in a name that Java then ignores, as the zero
 * width non-joiner, so that two names that differ in TypeScript would be one in Java: they are taken for characters Java
 * does not have.
 */
@Internal
public final class JavaNames {

    private JavaNames() {
    }

    /**
     * @param character A character of a name, but for the first
     * @return Whether a name of Java may have the character, and tells names apart by it
     */
    public static boolean isPart(int character) {
        return Character.isJavaIdentifierPart(character) && !Character.isIdentifierIgnorable(character);
    }

    /**
     * @param name A name without dots
     * @return Whether it is made of what a name of Java is made of, which a word of the language is too
     */
    public static boolean isIdentifier(String name) {
        return SourceVersion.isIdentifier(name) && name.codePoints().allMatch(JavaNames::isPart);
    }
}
