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
import org.jspecify.annotations.Nullable;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The documentation comment of a TypeScript declaration, as the tools of Micronaut read documentation: the text of
 * the comment without its markers, with the tags at the end, each on a line of its own, as the text of a Javadoc
 * comment is. The tools that describe an application, such as the ones that write an OpenAPI document or a JSON
 * schema, take the description of a type, of an operation and of a parameter from it.
 */
@Internal
public final class TypeScriptDocumentation {

    private static final Pattern RETURNS = Pattern.compile("(?m)^@returns\\b");

    private TypeScriptDocumentation() {
    }

    /**
     * @param comment A documentation comment as it is written, from its opening to its closing marker
     * @return The text of the comment: without the markers and without the asterisk each line starts with. The tag
     *     {@code @returns} is given the name Javadoc has for it, {@code @return}, which is what those tools look for.
     */
    public static String clean(String comment) {
        String text = comment.strip();
        if (text.startsWith("/**")) {
            text = text.substring(3);
        }
        if (text.endsWith("*/")) {
            text = text.substring(0, text.length() - 2);
        }
        StringBuilder cleaned = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            String content = line.strip();
            if (content.startsWith("*")) {
                content = content.substring(1);
                if (content.startsWith(" ")) {
                    content = content.substring(1);
                }
            }
            cleaned.append(content.stripTrailing()).append('\n');
        }
        return RETURNS.matcher(cleaned.toString().strip()).replaceAll("@return");
    }

    /**
     * @param documentation The text of a comment, from {@link #clean(String)}
     * @return What it says before its first tag
     */
    public static String description(String documentation) {
        StringBuilder description = new StringBuilder();
        for (String line : documentation.split("\n", -1)) {
            if (line.startsWith("@")) {
                break;
            }
            description.append(line).append('\n');
        }
        return description.toString().strip();
    }

    /**
     * @param documentation The text of the comment of a method or a constructor, from {@link #clean(String)}
     * @param parameter The name of a parameter
     * @return What the comment says about the parameter in a {@code @param} tag, or null if it has no such tag. A
     *     type in braces and a hyphen after the name, which some write, are left out.
     */
    public static @Nullable String parameter(String documentation, String parameter) {
        Matcher tag = Pattern.compile("(?m)^@param\\s+(?:\\{[^}]*\\}\\s+)?" + Pattern.quote(parameter) + "(?![\\w$])[ \\t]*-?[ \\t]*").matcher(documentation);
        if (!tag.find()) {
            return null;
        }
        StringBuilder text = new StringBuilder();
        for (String line : documentation.substring(tag.end()).split("\n", -1)) {
            if (line.startsWith("@")) {
                break;
            }
            text.append(line).append('\n');
        }
        String said = text.toString().strip();
        return said.isEmpty() ? null : said;
    }
}
