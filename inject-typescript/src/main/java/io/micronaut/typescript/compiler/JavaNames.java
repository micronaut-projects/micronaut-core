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
 * The names of TypeScript in Java. Both allow some characters in a name that Java then ignores, as the zero width
 * non-joiner, so that two names that differ in TypeScript would be one in Java: they are taken for characters Java does not
 * have.
 */
@Internal
public final class JavaNames {

    private static final String TYPE_PREFIX = "T_";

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

    /**
     * A property may have any name in TypeScript, as in {@code "event-type": string}, and a variable one that is a word of
     * Java. The dollar sign, which Java has too, is left out with the characters Java does not have: the generator of the
     * sources reads it in the name of a variable as the start of a placeholder.
     *
     * <p>Two names are never the same in Java, or a method with a parameter of each would not compile: an underscore that
     * starts what reads as such a code is written as its code itself, and a name that is a word of Java but for the
     * underscores it ends with has one more of them, as the word has.</p>
     *
     * @param name The name of a property or a parameter
     * @return The name of the Java field or parameter that stands for it, with the code of each character it cannot have:
     *     {@code _x2d_} for a hyphen
     */
    public static String variable(String name) {
        String java = written(name);
        int end = java.length();
        while (end > 0 && java.charAt(end - 1) == '_') {
            end--;
        }
        return end == 0 || SourceVersion.isKeyword(java.substring(0, end)) ? java + "_" : java;
    }

    /**
     * A type parameter may have any name in TypeScript that is no word of it, as {@code record} or {@code native}, which no
     * type of Java can have. The generator of the sources takes the name for that of a class where it writes a bound or a
     * cast, and a class for something whose name starts with a capital letter, which no word of Java does. What starts
     * otherwise is given a prefix, and so is what starts with the prefix, for no two names to be the same.
     *
     * @param name The name of a type parameter
     * @return The name of the type parameter of Java that stands for it: {@code T_record} for {@code record}, and otherwise
     *     its name with the code of each character it cannot have, as that of a {@link #variable}
     */
    static String typeVariable(String name) {
        String java = written(name);
        return !Character.isUpperCase(java.codePointAt(0)) || java.startsWith(TYPE_PREFIX) ? TYPE_PREFIX + java : java;
    }

    // A name of what Java has, with the code of each character it does not have
    private static String written(String name) {
        int[] characters = name.codePoints().toArray();
        if (characters.length == 0) {
            return "_x_";
        }
        StringBuilder java = new StringBuilder(name.length() + 1);
        for (int i = 0; i < characters.length; i++) {
            if (isWritten(characters[i], i == 0) && (characters[i] != '_' || !isCode(characters, i + 1))) {
                java.appendCodePoint(characters[i]);
            } else {
                java.append("_x").append(Integer.toHexString(characters[i])).append('_');
            }
        }
        return java.toString();
    }

    // Whether a character is written into the name as it is
    private static boolean isWritten(int character, boolean first) {
        return character != '$' && (first ? Character.isJavaIdentifierStart(character) : isPart(character));
    }

    // Whether what follows an underscore in a name would read, with it, as the code of a character
    private static boolean isCode(int[] characters, int start) {
        if (start == characters.length || characters[start] != 'x') {
            return false;
        }
        int end = start + 1;
        while (end < characters.length && (characters[end] >= '0' && characters[end] <= '9' || characters[end] >= 'a' && characters[end] <= 'f')) {
            end++;
        }
        // the code of the character that comes next starts with the underscore this one would end with
        return end < characters.length && (characters[end] == '_' || !isWritten(characters[end], false));
    }
}
