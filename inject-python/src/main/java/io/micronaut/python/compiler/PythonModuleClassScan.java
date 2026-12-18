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
package io.micronaut.python.compiler;

import io.micronaut.core.annotation.Internal;

import java.util.ArrayDeque;
import java.util.regex.Pattern;

/**
 * The statements of a module seen in order by {@link #mayGenerateModuleClass}: the open blocks, and whether
 * the last statement was a decorator of the module body.
 */
@Internal
final class PythonModuleClassScan {
    // a public name declared with a type annotation: the processor keeps only typed script attributes
    private static final Pattern PYTHON_PUBLIC_DECLARATION = Pattern.compile("(?!_)" + IncrementalCompilation.PYTHON_IDENTIFIER + "\\s*:");
    // a call statement, which may be a module annotation (Controller("/x"))
    // possessive: an identifier never gives characters back to the dots and spaces that follow it, and this
    // keeps the repetition from backtracking (and from growing the stack) on a long dotted name
    private static final String PYTHON_IDENTIFIER_POSSESSIVE = "[\\p{L}\\p{Nl}_][" + IncrementalCompilation.PYTHON_IDENTIFIER_PART + "]*+";
    private static final Pattern PYTHON_CALL_STATEMENT = Pattern.compile(
        PYTHON_IDENTIFIER_POSSESSIVE + "(?:\\s*+\\.\\s*+" + PYTHON_IDENTIFIER_POSSESSIVE + ")*+\\s*+\\("
    );
    // the header of a compound statement
    private static final Pattern PYTHON_BLOCK_KEYWORD = Pattern.compile(
        "(?:async\\s+)?(?:def|class|if|elif|else|for|while|with|try|except|finally)\\b"
    );
    // match and case are soft keywords, so "match = ..." is an assignment, not the header of a block
    private static final Pattern PYTHON_SOFT_BLOCK_KEYWORD = Pattern.compile("(?:match|case)\\b(?!\\s*[=:.,)\\]])(?=.*:$)");

    // the open blocks: their indentation and whether each is a function
    private final ArrayDeque<IncrementalCompilation.PythonScope> blocks = new ArrayDeque<>();
    private boolean decorated;

    private PythonModuleClassScan() {
    }

    /**
     * Whether the processor may generate a Java class for the module, which it does when the module has
     * script attributes, script functions or module annotations (see {@code micronaut_processor.py}). A text
     * scan cannot resolve decorators, so it errs towards {@code true}: any decorated top-level function, any
     * public name declared with a type annotation ({@code LIMIT: int = 10}) in the module body or directly in
     * the body of a top-level function (the processor takes those as script attributes too), and any call
     * statement in the module body. An assignment without an annotation ({@code LIMIT = 10}) does not count,
     * as the processor drops untyped script attributes, and neither do names declared under {@code if},
     * {@code try}, {@code for} or {@code with}, in a class body, or in a method. A body on the line of its
     * header ({@code def make(): limit: int = 1}) is read as a statement of that block.
     * <p>The answer only predicts the types of the source before compiling: a decorator the processor does not
     * take as a script function (one defined in the module itself) still counts here, and the types the
     * processing reports generating decide the owner of the class files afterwards.</p>
     *
     * @param statements The source with string literals and comments blanked ({@code IncrementalCompilation.logicalStatements})
     * @return {@code false} when the module certainly has no Java class of its own
     */
    static boolean mayGenerateModuleClass(String statements) {
        PythonModuleClassScan scan = new PythonModuleClassScan();
        int depth = 0;
        for (String line : statements.lines().toList()) {
            int lineDepth = depth;
            depth = Math.max(0, depth + IncrementalCompilation.bracketDelta(line));
            String stripped = line.strip();
            // continuation lines of a bracket, and the quotes left of a blanked string literal, are not statements
            boolean statement = lineDepth == 0 && !stripped.chars().allMatch(c -> c == '"' || c == '\'');
            if (statement && scan.generatesModuleMember(line.length() - line.stripLeading().length(), stripped)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a statement may give the module a Java class of its own.
     *
     * @param indentation The indentation of the statement
     * @param statement The statement, stripped
     * @return {@code true} when it may
     */
    private boolean generatesModuleMember(int indentation, String statement) {
        while (!blocks.isEmpty() && indentation <= blocks.peek().indentation()) {
            blocks.removeFirst();
        }
        if (statement.startsWith("@")) {
            decorated = blocks.isEmpty();
            return false;
        }
        if (isBlockHeader(statement)) {
            return blockHeader(indentation, statement);
        }
        decorated = false;
        return isModuleMember(statement);
    }

    private boolean blockHeader(int indentation, String header) {
        boolean function = isFunctionHeader(header);
        if (function && decorated && blocks.isEmpty()) {
            return true;
        }
        decorated = false;
        blocks.addFirst(new IncrementalCompilation.PythonScope(indentation, function));
        // a body on the line of its header (def make(): limit: int = 1) is a statement of the block just opened
        int end = headerEnd(header);
        String body = end == -1 ? "" : header.substring(end + 1).strip();
        return !body.isEmpty() && isModuleMember(body);
    }

    /**
     * Whether a simple statement of the current block is a member of the module's Java class: a public name
     * declared with a type annotation in the module body or in the body of a function, or a call statement
     * (which may be a module annotation) in the module body.
     */
    private boolean isModuleMember(String statement) {
        boolean moduleBody = blocks.isEmpty();
        boolean functionBody = !moduleBody && blocks.stream().allMatch(IncrementalCompilation.PythonScope::function);
        return ((moduleBody || functionBody) && PYTHON_PUBLIC_DECLARATION.matcher(statement).lookingAt())
            || (moduleBody && PYTHON_CALL_STATEMENT.matcher(statement).lookingAt());
    }

    private static boolean isBlockHeader(String statement) {
        return PYTHON_BLOCK_KEYWORD.matcher(statement).lookingAt() || PYTHON_SOFT_BLOCK_KEYWORD.matcher(statement).lookingAt();
    }

    private static boolean isFunctionHeader(String header) {
        return header.startsWith("def") || (header.startsWith("async") && header.substring("async".length()).strip().startsWith("def"));
    }

    /**
     * The index of the colon ending the header of a compound statement: the first colon outside brackets that is
     * not the walrus operator, or {@code -1}.
     *
     * @param header The header, with string literals blanked
     * @return The index of the colon
     */
    private static int headerEnd(String header) {
        int depth = 0;
        for (int i = 0; i < header.length(); i++) {
            char c = header.charAt(i);
            depth += switch (c) {
                case '(', '[', '{' -> 1;
                case ')', ']', '}' -> -1;
                default -> 0;
            };
            boolean walrus = i + 1 < header.length() && header.charAt(i + 1) == '=';
            if (c == ':' && depth == 0 && !walrus) {
                return i;
            }
        }
        return -1;
    }
}
