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
import io.micronaut.typescript.compiler.SourceWraps.Wrap;
import io.micronaut.typescript.compiler.api.TscSourceFile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Makes what the catch clauses of a module caught go through a function of the run time. A Java method that throws
 * hands JavaScript the Java exception. Where that is the exception of an error class of TypeScript, the code that
 * catches it expects an error of the class, and the function gives it one. A clause that binds a name is given one
 * assignment where its block starts:
 * <pre>{@code
 * catch (e) { e = __micronautCaught(e); report(e); }
 * }</pre>
 * <p>A clause that takes the error apart with a pattern binds a name of its own, and the pattern is given what the
 * function hands back, in the block:</p>
 * <pre>{@code
 * catch (__micronautError) { let { message } = __micronautCaught(__micronautError); report(message); }
 * }</pre>
 *
 * <p>The clauses are found in the syntax tree of the source, so a method named {@code catch} is none. The change is
 * made to the copy of the sources the JavaScript is emitted from: the pattern stays where it was written, what is
 * between it and the brace of the block is overwritten with spaces, and every line stays the line it was.</p>
 */
@Internal
final class CatchClauses {

    /** The function of the run time that what was caught goes through. */
    static final String FUNCTION = "__micronautCaught";
    /** The name a clause with a pattern binds what it caught to, with a number after it where the file has the name. */
    static final String PLACEHOLDER = "__micronautError";

    // before what else is put where a block starts, such as what brings the context of a function back
    private static final int RANK = -1;

    private CatchClauses() {
    }

    /**
     * @param parsed The sources as the compiler parsed them
     * @param files The files to emit JavaScript for
     * @return What is changed in each file that has a catch clause that binds what it caught, by the file
     */
    static Map<String, Change> changes(List<TscSourceFile> parsed, Set<String> files) {
        Map<String, Change> all = new LinkedHashMap<>();
        for (TscSourceFile file : parsed) {
            if (files.contains(file.fileName())) {
                Change change = changes(file);
                if (!change.wraps().isEmpty()) {
                    all.put(file.fileName(), change);
                }
            }
        }
        return all;
    }

    private static Change changes(TscSourceFile file) {
        List<Wrap> wraps = new ArrayList<>();
        List<int[]> blanks = new ArrayList<>();
        String text = file.text();
        // the name a pattern's clause binds, which nothing of the file is named
        String placeholder = PLACEHOLDER;
        for (int count = 1; text.contains(placeholder); count++) {
            placeholder = PLACEHOLDER + count;
        }
        for (int node = 1; node < file.nodeCount(); node++) {
            if (!file.is(node, "CatchClause")) {
                continue;
            }
            int declaration = file.child(node, "variableDeclaration");
            int block = file.child(node, "block");
            int name = declaration == 0 ? 0 : file.child(declaration, "name");
            if (name == 0 || block == 0) {
                // catch { }, which binds nothing
                continue;
            }
            int brace = JavaAnnotationDecorators.tokenStart(text, file.pos(block), file.end(block));
            if (brace >= text.length() || text.charAt(brace) != '{') {
                continue;
            }
            if (file.is(name, "Identifier")) {
                String binding = file.text(name);
                wraps.add(new Wrap(brace + 1, brace + 1, " " + binding + " = " + FUNCTION + "(" + binding + ");", "", RANK));
            } else {
                int start = JavaAnnotationDecorators.tokenStart(text, file.pos(declaration), file.end(declaration));
                int end = file.end(declaration);
                wraps.add(new Wrap(start, start, placeholder + ") { let ", "", RANK));
                wraps.add(new Wrap(end, end, " = " + FUNCTION + "(" + placeholder + ");", "", RANK));
                // the parenthesis that closes the clause and the brace of the block, which the prefix stands for
                blanks.add(new int[] {end, brace + 1});
            }
        }
        return new Change(wraps, blanks);
    }

    /**
     * What is changed in a source.
     *
     * @param wraps What is put in, by the offsets of the source
     * @param blanks Where the source is overwritten with spaces, each from where it starts to where it ends
     */
    record Change(List<Wrap> wraps, List<int[]> blanks) {

        /**
         * @param text The text of the source, with what else was overwritten
         * @return The text with these places overwritten with spaces, but for the ends of lines
         */
        String blank(String text) {
            if (blanks.isEmpty()) {
                return text;
            }
            char[] changed = text.toCharArray();
            for (int[] blank : blanks) {
                for (int i = blank[0]; i < blank[1]; i++) {
                    if (changed[i] != '\n' && changed[i] != '\r') {
                        changed[i] = ' ';
                    }
                }
            }
            return new String(changed);
        }
    }
}
