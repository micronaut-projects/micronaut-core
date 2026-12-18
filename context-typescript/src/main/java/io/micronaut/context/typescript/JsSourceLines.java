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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;

/**
 * Which line of a TypeScript source each line of a module was emitted for, read from the table the build wrote beside
 * the module. The run time asks it when an error leaves JavaScript, so that the stack trace names the line that was
 * written.
 */
@Internal
final class JsSourceLines {

    private final String source;
    // for each line of the JavaScript, pairs of a column and the line of the source that starts there
    private final int[][] lines;

    private JsSourceLines(String source, int[][] lines) {
        this.source = source;
        this.lines = lines;
    }

    /**
     * @param table The table: the source on the first line, then {@code column:line} pairs for each line of the module
     * @return The lines
     */
    static JsSourceLines parse(String table) {
        String[] rows = table.split("\n", -1);
        int[][] lines = new int[Math.max(0, rows.length - 1)][];
        for (int i = 1; i < rows.length; i++) {
            String row = rows[i].strip();
            if (row.isEmpty()) {
                lines[i - 1] = new int[0];
                continue;
            }
            String[] pairs = row.split(" ");
            int[] entries = new int[pairs.length * 2];
            for (int j = 0; j < pairs.length; j++) {
                int separator = pairs[j].indexOf(':');
                entries[j * 2] = Integer.parseInt(pairs[j], 0, separator, 10);
                entries[j * 2 + 1] = Integer.parseInt(pairs[j], separator + 1, pairs[j].length(), 10);
            }
            lines[i - 1] = entries;
        }
        return new JsSourceLines(rows[0], lines);
    }

    /**
     * @return The TypeScript source, as its path below the source directory
     */
    String source() {
        return source;
    }

    /**
     * @param line A line of the module, counted from one
     * @return The lines of the source that line was emitted for, each once and counted from one: none where nothing
     *     of the source is there, as on a line the build wrote
     */
    int[] sources(int line) {
        if (line < 1 || line > lines.length) {
            return new int[0];
        }
        int[] entries = lines[line - 1];
        int[] found = new int[entries.length / 2];
        int count = 0;
        for (int i = 1; i < entries.length; i += 2) {
            boolean seen = entries[i] == 0;
            for (int j = 0; j < count && !seen; j++) {
                seen = found[j] == entries[i];
            }
            if (!seen) {
                found[count++] = entries[i];
            }
        }
        return count == found.length ? found : java.util.Arrays.copyOf(found, count);
    }

    /**
     * @param line A line of the module, counted from one
     * @param column A column of that line, counted from one
     * @return The line of the source it was emitted for, counted from one, or zero if nothing of the source is there
     */
    int line(int line, int column) {
        if (line < 1 || line > lines.length) {
            return 0;
        }
        int[] entries = lines[line - 1];
        int found = 0;
        for (int i = 0; i < entries.length; i += 2) {
            if (entries[i] > column - 1 && found != 0) {
                break;
            }
            found = entries[i + 1];
        }
        return found;
    }
}
