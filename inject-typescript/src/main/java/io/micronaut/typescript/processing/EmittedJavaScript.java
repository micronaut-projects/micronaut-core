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
package io.micronaut.typescript.processing;

import io.micronaut.core.annotation.Internal;

import java.util.BitSet;

/**
 * Where the JavaScript the compiler emitted for a module has code, and where it has comments and the text of
 * strings, template literals and regular expressions: what the build looks for in the module by a pattern, an
 * import or a class declaration, is code, and the same words in a comment or a string are not.
 */
@Internal
final class EmittedJavaScript {

    // the characters after which a slash starts a regular expression and does not divide
    private static final String BEFORE_EXPRESSION = "(,=:[!&|?{};+-*%<>~^";

    private final BitSet text;

    private EmittedJavaScript(BitSet text) {
        this.text = text;
    }

    /**
     * @param javaScript The JavaScript of a module
     * @return Where it has code
     */
    static EmittedJavaScript read(String javaScript) {
        BitSet text = new BitSet(javaScript.length());
        int length = javaScript.length();
        char last = 0;
        String lastWord = "";
        int i = 0;
        while (i < length) {
            char c = javaScript.charAt(i);
            char next = i + 1 < length ? javaScript.charAt(i + 1) : 0;
            int end;
            if (c == '/' && next == '/') {
                end = javaScript.indexOf('\n', i);
                end = end < 0 ? length : end;
            } else if (c == '/' && next == '*') {
                end = javaScript.indexOf("*/", i + 2);
                end = end < 0 ? length : end + 2;
            } else if (c == '"' || c == '\'' || c == '`') {
                end = endOfQuoted(javaScript, i, c);
            } else if (c == '/' && (last == 0 || BEFORE_EXPRESSION.indexOf(last) >= 0 || lastWord.equals("return") || lastWord.equals("typeof"))) {
                end = endOfRegularExpression(javaScript, i);
            } else {
                if (!Character.isWhitespace(c)) {
                    // a word goes on where the character before this one was part of it
                    boolean inWord = i > 0 && Character.isJavaIdentifierPart(javaScript.charAt(i - 1)) && Character.isJavaIdentifierPart(last);
                    lastWord = Character.isJavaIdentifierPart(c) ? (inWord ? lastWord + c : String.valueOf(c)) : "";
                    last = c;
                }
                i++;
                continue;
            }
            text.set(i, end);
            // what follows a string or a regular expression is an operator, as after a name
            last = 'a';
            lastWord = "";
            i = end;
        }
        return new EmittedJavaScript(text);
    }

    /**
     * @param position A position in the module
     * @return Whether the character there is code, and no comment nor the text of a literal
     */
    boolean isCode(int position) {
        return !text.get(position);
    }

    private static int endOfQuoted(String source, int start, char quote) {
        int depth = 0;
        for (int i = start + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\') {
                i++;
            } else if (quote == '`' && c == '$' && i + 1 < source.length() && source.charAt(i + 1) == '{') {
                // a substitution of a template literal is counted with the literal: an import is no expression
                depth++;
                i++;
            } else if (quote == '`' && c == '}' && depth > 0) {
                depth--;
            } else if (c == quote && depth == 0) {
                return i + 1;
            } else if (c == '\n' && quote != '`') {
                return i;
            }
        }
        return source.length();
    }

    private static int endOfRegularExpression(String source, int start) {
        boolean inClass = false;
        for (int i = start + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '[') {
                inClass = true;
            } else if (c == ']') {
                inClass = false;
            } else if (c == '/' && !inClass) {
                return i + 1;
            } else if (c == '\n') {
                return i;
            }
        }
        return source.length();
    }
}
