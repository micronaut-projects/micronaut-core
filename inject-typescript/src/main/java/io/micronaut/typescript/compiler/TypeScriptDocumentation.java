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

    private static final Pattern RETURNS = Pattern.compile("(?m)^@returns\\b(?:[ \\t]*\\{[^}\\n]*})?");
    private static final Pattern PARAM = Pattern.compile("(?m)^@(?:param|arg|argument)[ \\t]+(?:\\{[^}\\n]*}[ \\t]+)?\\[?([\\w$]+)(?:=[^]\\n]*)?]?[ \\t]*(?:-[ \\t]*)?");
    private static final Pattern TYPE_PARAM = Pattern.compile("(?m)^@(?:typeParam|template)[ \\t]+([\\w$]+)[ \\t]*(?:-[ \\t]*)?");
    // {@link Books.find | the method}, {@linkcode Books} and {@link https://example.com the page}
    private static final Pattern LINK = Pattern.compile("\\{@(link|linkcode|linkplain)[ \\t]+([^}\\s|]+)(?:[ \\t]*\\|[ \\t]*|[ \\t]+)?([^}]*)}");

    private TypeScriptDocumentation() {
    }

    /**
     * @param text The source text of a documentation comment, which the compiler begins where the declaration before
     *     it ends
     * @return The comment from its opening marker, without the comments that are written before it
     */
    static String written(String text) {
        int start = 0;
        while (true) {
            while (start < text.length() && Character.isWhitespace(text.charAt(start))) {
                start++;
            }
            int end;
            if (text.startsWith("//", start)) {
                end = text.indexOf('\n', start);
            } else if (text.startsWith("/*", start)) {
                int closed = text.indexOf("*/", start + 2);
                end = closed < 0 ? -1 : closed + 2;
            } else {
                end = -1;
            }
            if (end < 0 || text.substring(end).isBlank()) {
                return text.substring(start);
            }
            start = end;
        }
    }

    /**
     * @param comment A documentation comment as it is written, from its opening to its closing marker
     * @return The text of the comment: without the markers and without the asterisk each line starts with. The tags
     *     are those of Javadoc, which is what those tools look for: {@code @return}, a {@code @param} without the type
     *     and the hyphen some write, and a link to a member, {@code Books#find}. A link to a page is an anchor.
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
        String tags = RETURNS.matcher(cleaned.toString().strip()).replaceAll("@return");
        tags = TYPE_PARAM.matcher(PARAM.matcher(tags).replaceAll("@param $1 ")).replaceAll("@param <$1> ");
        return LINK.matcher(tags).replaceAll(link -> Matcher.quoteReplacement(link(link.group(1), link.group(2), link.group(3).strip())));
    }

    private static String link(String tag, String target, String text) {
        if (target.startsWith("http://") || target.startsWith("https://")) {
            return "<a href=\"" + target + "\">" + (text.isEmpty() ? target : text) + "</a>";
        }
        // the last part of a name is a member where the part before it is a type
        int dot = target.lastIndexOf('.');
        int owner = target.lastIndexOf('.', dot - 1) + 1;
        boolean member = dot > 0 && Character.isUpperCase(target.charAt(owner)) && Character.isLowerCase(target.charAt(dot + 1 < target.length() ? dot + 1 : dot));
        String named = member ? target.substring(0, dot) + "#" + target.substring(dot + 1) : target;
        return "{@" + (tag.equals("linkplain") ? tag : "link") + " " + named + (text.isEmpty() ? "" : " " + text) + "}";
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
        Matcher tag = Pattern.compile("(?m)^@param\\s+(?:\\{[^}]*}\\s+)?" + Pattern.quote(parameter) + "(?![\\w$])[ \\t]*-?[ \\t]*").matcher(documentation);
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
