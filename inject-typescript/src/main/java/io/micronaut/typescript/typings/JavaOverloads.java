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
package io.micronaut.typescript.typings;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What tells overloads apart to TypeScript: the types of their parameters, and not their names. A method that
 * overrides another and names a parameter otherwise is the same overload.
 */
final class JavaOverloads {

    // the name a parameter is written with, before its type: name:, name?: and ...name:
    private static final Pattern NAME = Pattern.compile("^\\s*(?:\\.\\.\\.)?[\\p{L}\\p{N}_$]+\\??:\\s*");

    private JavaOverloads() {
    }

    /**
     * @param parameters The parameters of an overload as they are declared, {@code index: int, element: E}
     * @return Their types, as they are declared and without the names, {@code int, E}, where a rest parameter keeps
     *     its dots
     */
    static String types(String parameters) {
        return String.join(", ", typesOf(parameters));
    }

    /**
     * @param parameters The parameters of an overload as they are declared
     * @return The type of each
     */
    static List<String> typesOf(String parameters) {
        List<String> types = new ArrayList<>();
        for (String parameter : split(parameters)) {
            String type = NAME.matcher(parameter).replaceFirst("");
            types.add(parameter.strip().startsWith("...") ? "..." + type : type);
        }
        return types;
    }

    // the parameters, at the commas that are not inside a type: a function type has commas of its own
    private static List<String> split(String parameters) {
        List<String> split = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < parameters.length(); i++) {
            char c = parameters.charAt(i);
            if (c == '(' || c == '<' || c == '[' || c == '{') {
                depth++;
            } else if ((c == ')' || c == ']' || c == '}' || c == '>' && (i == 0 || parameters.charAt(i - 1) != '=')) && depth > 0) {
                depth--;
            } else if (c == ',' && depth == 0) {
                split.add(parameters.substring(start, i));
                start = i + 1;
            }
        }
        if (start < parameters.length() || !split.isEmpty()) {
            split.add(parameters.substring(start));
        }
        return split;
    }
}
