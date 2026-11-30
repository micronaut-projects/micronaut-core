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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the source map the compiler writes beside a module into a table the run time reads without a parser: the
 * name of the TypeScript source, and for every line of the JavaScript the columns at which a line of the source
 * starts. An error then names the line that was written, and not the line that was emitted.
 *
 * <p>The table is text. Its first line is the source. Each line after it stands for one line of the JavaScript and
 * holds {@code column:line} pairs, the column counted from zero and the line from one.</p>
 */
@Internal
final class SourceLines {

    private static final Pattern MAPPINGS = Pattern.compile("\"mappings\"\\s*:\\s*\"([^\"]*)\"");
    private static final String BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    private static final Pattern SOURCES = Pattern.compile("\"sources\"\\s*:\\s*\\[[^\\]]*]");
    private static final Pattern SOURCE_ROOT = Pattern.compile("\"sourceRoot\"\\s*:\\s*\"[^\"]*\"");
    private static final String COMMENT = "//# sourceMappingURL=";

    private SourceLines() {
    }

    /**
     * Puts the source map of a module into the module, as the comment at its end that names the map: a debugger
     * that is shown the module then shows the TypeScript source, and stops where a breakpoint is set in it. The
     * compiler names the map as a file beside the module, which is no file a debugger can read where the modules
     * are resources of a class path.
     *
     * @param javaScript The module, as the compiler emitted it
     * @param sourceMap The source map of the module, version 3
     * @param address The address of the TypeScript source for a debugger, as a {@code file:} address of the file a
     *     developer edits, or null to leave what the compiler wrote, a path from the module to the source
     * @return The module with its map inside it
     */
    static String inlined(String javaScript, String sourceMap, @Nullable String address) {
        String map = sourceMap.strip();
        if (address != null) {
            String quoted = '"' + address.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
            map = SOURCES.matcher(map).replaceFirst(Matcher.quoteReplacement("\"sources\":[" + quoted + "]"));
            map = SOURCE_ROOT.matcher(map).replaceFirst(Matcher.quoteReplacement("\"sourceRoot\":\"\""));
        }
        String comment = COMMENT + "data:application/json;base64," + Base64.getEncoder().encodeToString(map.getBytes(StandardCharsets.UTF_8)) + "\n";
        // the comment the compiler wrote is the last line of the module
        int named = javaScript.lastIndexOf(COMMENT);
        int ends = named < 0 ? -1 : javaScript.indexOf('\n', named);
        if (named >= 0 && (ends < 0 || ends >= javaScript.stripTrailing().length())) {
            return javaScript.substring(0, named) + comment;
        }
        return (javaScript.endsWith("\n") ? javaScript : javaScript + "\n") + comment;
    }

    /**
     * @param sourceMap The source map of a module, version 3
     * @param source The TypeScript source the module was emitted for, as an error should name it
     * @return The table, or an empty string if the map has no mappings
     */
    static String table(String sourceMap, String source) {
        Matcher matcher = MAPPINGS.matcher(sourceMap);
        if (!matcher.find()) {
            return "";
        }
        StringBuilder table = new StringBuilder(source).append('\n');
        // a mapping gives the line of the source relative to the one before it, across the lines of the JavaScript
        int sourceLine = 0;
        for (String generatedLine : matcher.group(1).split(";", -1)) {
            int column = 0;
            int written = -1;
            boolean first = true;
            for (String segment : generatedLine.split(",")) {
                if (segment.isEmpty()) {
                    continue;
                }
                int[] fields = decode(segment);
                if (fields.length == 0) {
                    // a segment that is no base 64, which says nothing
                    continue;
                }
                column += fields[0];
                if (fields.length < 4) {
                    // a column that maps to nothing of the source
                    continue;
                }
                sourceLine += fields[2];
                if (sourceLine != written) {
                    if (!first) {
                        table.append(' ');
                    }
                    table.append(column).append(':').append(sourceLine + 1);
                    written = sourceLine;
                    first = false;
                }
            }
            table.append('\n');
        }
        return table.toString();
    }

    // The numbers of one segment, each a base 64 variable-length quantity with its sign in the lowest bit
    private static int[] decode(String segment) {
        int[] fields = new int[5];
        int count = 0;
        int value = 0;
        int shift = 0;
        for (int i = 0; i < segment.length() && count < fields.length; i++) {
            int digit = BASE64.indexOf(segment.charAt(i));
            if (digit < 0) {
                break;
            }
            value |= (digit & 31) << shift;
            if ((digit & 32) != 0) {
                shift += 5;
            } else {
                fields[count++] = (value & 1) != 0 ? -(value >>> 1) : value >>> 1;
                value = 0;
                shift = 0;
            }
        }
        return java.util.Arrays.copyOf(fields, count);
    }
}
