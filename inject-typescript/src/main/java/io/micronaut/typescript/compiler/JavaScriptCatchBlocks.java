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

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;

/**
 * Makes what the catch blocks of a module caught go through a function of the run time. A Java method that throws
 * hands JavaScript the Java exception. Where that is the exception of an error class of TypeScript, the code that
 * catches it expects an error of the class, and the function gives it one. The compiler has no place for such a
 * change, so it is made to the JavaScript the compiler emitted: one assignment at the start of each catch block, on
 * the line of its brace, so that every line stays the line it was.
 *
 * <p>The JavaScript is read far enough to tell code from strings, templates, comments and regular expressions. If
 * it cannot be read to its end with every brace closed, it is left as it is.</p>
 */
@Internal
public final class JavaScriptCatchBlocks {

    // after one of these words a slash starts a regular expression, and after any other word it divides
    private static final Set<String> BEFORE_EXPRESSION = Set.of("return", "typeof", "case", "in", "of", "delete", "void", "throw", "new", "else", "do",
        "yield", "await", "instanceof");
    private static final String PLACEHOLDER = "__micronautError";

    private JavaScriptCatchBlocks() {
    }

    /**
     * @param source The JavaScript of a module
     * @param function The name of the function that what was caught goes through
     * @return The module with every catch block changed, or null if the source could not be read reliably
     */
    public static @Nullable String convert(String source, String function) {
        StringBuilder out = new StringBuilder(source.length() + 64);
        int length = source.length();
        // the braces open in the code of each template that is being read, the innermost last; -1 for the module
        Deque<Integer> templates = new ArrayDeque<>();
        int braces = 0;
        // the last character and the last word of code, which say what a slash is
        char last = 0;
        String lastWord = "";
        int i = 0;
        while (i < length) {
            char c = source.charAt(i);
            char next = i + 1 < length ? source.charAt(i + 1) : 0;
            if (c == '/' && next == '/') {
                int end = source.indexOf('\n', i);
                end = end < 0 ? length : end;
                out.append(source, i, end);
                i = end;
            } else if (c == '/' && next == '*') {
                int end = source.indexOf("*/", i + 2);
                if (end < 0) {
                    return null;
                }
                out.append(source, i, end + 2);
                i = end + 2;
            } else if (c == '\'' || c == '"') {
                int end = endOfString(source, i, c);
                if (end < 0) {
                    return null;
                }
                out.append(source, i, end);
                i = end;
                last = c;
                lastWord = "";
            } else if (c == '`' || c == '}' && braces == 0 && !templates.isEmpty()) {
                if (c == '}') {
                    // the end of the code of a template: its text goes on
                    braces = templates.pop();
                }
                int end = endOfTemplateText(source, i + 1);
                if (end < 0) {
                    return null;
                }
                out.append(source, i, end);
                if (source.charAt(end - 1) == '{') {
                    // the code of the template, which ends at the brace that closes it
                    templates.push(braces);
                    braces = 0;
                    last = '{';
                } else {
                    last = '`';
                }
                lastWord = "";
                i = end;
            } else if (c == '/' && startsExpression(last, lastWord)) {
                int end = endOfRegularExpression(source, i);
                if (end < 0) {
                    return null;
                }
                out.append(source, i, end);
                i = end;
                last = '/';
                lastWord = "";
            } else if (Character.isJavaIdentifierStart(c)) {
                int end = i + 1;
                while (end < length && Character.isJavaIdentifierPart(source.charAt(end))) {
                    end++;
                }
                String word = source.substring(i, end);
                int block = word.equals("catch") && last != '.' ? catchBlock(source, end) : -1;
                if (block < 0) {
                    out.append(word);
                    i = end;
                } else {
                    // from the word to the brace that opens the block, which the assignment follows
                    String binding = source.substring(source.indexOf('(', end) + 1, source.lastIndexOf(')', block)).trim();
                    if (isName(binding)) {
                        out.append(source, i, block + 1).append(' ').append(binding).append(" = ").append(function).append('(').append(binding).append(");");
                    } else {
                        // a pattern takes the error apart: it is given the error the function hands back
                        out.append("catch (").append(PLACEHOLDER).append(") { let ").append(binding).append(" = ").append(function).append('(').append(PLACEHOLDER).append(");");
                    }
                    braces++;
                    i = block + 1;
                    last = ';';
                    word = "";
                }
                last = block < 0 ? 'a' : last;
                lastWord = word;
            } else {
                if (c == '{') {
                    braces++;
                } else if (c == '}') {
                    braces--;
                    if (braces < 0) {
                        return null;
                    }
                }
                out.append(c);
                if (!Character.isWhitespace(c)) {
                    last = Character.isDigit(c) ? 'a' : c;
                    lastWord = "";
                }
                i++;
            }
        }
        return braces == 0 && templates.isEmpty() ? out.toString() : null;
    }

    // Where the block of a catch clause opens, if what follows the word is one binding in parentheses and a brace.
    // A pattern that holds a string or a template is left alone: it is not read here.
    private static int catchBlock(String source, int from) {
        int i = skipSpace(source, from);
        if (i >= source.length() || source.charAt(i) != '(') {
            return -1;
        }
        int depth = 0;
        for (; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\'' || c == '"' || c == '`' || c == '/') {
                return -1;
            }
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
                if (depth == 0) {
                    break;
                }
            }
        }
        i = skipSpace(source, i + 1);
        return i < source.length() && source.charAt(i) == '{' ? i : -1;
    }

    private static int skipSpace(String source, int from) {
        int i = from;
        while (i < source.length() && Character.isWhitespace(source.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isName(String text) {
        if (text.isEmpty() || !Character.isJavaIdentifierStart(text.charAt(0))) {
            return false;
        }
        for (int i = 1; i < text.length(); i++) {
            if (!Character.isJavaIdentifierPart(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    // A slash starts a regular expression where an expression may start: after an operator, an opening bracket, or
    // a word such as return. After a name, a number or a closing bracket it divides.
    private static boolean startsExpression(char last, String lastWord) {
        if (last == 'a') {
            return BEFORE_EXPRESSION.contains(lastWord);
        }
        return last != ')' && last != ']' && last != '}' && last != '`' && last != '\'' && last != '"' && last != '/';
    }

    // The index after the quote that closes a string, or -1 if the line ends first
    private static int endOfString(String source, int start, char quote) {
        for (int i = start + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == quote) {
                return i + 1;
            } else if (c == '\n') {
                return -1;
            }
        }
        return -1;
    }

    // The index after the backtick that closes the text of a template, or after the brace that opens code in it
    private static int endOfTemplateText(String source, int from) {
        for (int i = from; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '`') {
                return i + 1;
            } else if (c == '$' && i + 1 < source.length() && source.charAt(i + 1) == '{') {
                return i + 2;
            }
        }
        return -1;
    }

    // The index after a regular expression and its flags, or -1 if the line ends first
    private static int endOfRegularExpression(String source, int start) {
        boolean inClass = false;
        for (int i = start + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '\n') {
                return -1;
            } else if (c == '[') {
                inClass = true;
            } else if (c == ']') {
                inClass = false;
            } else if (c == '/' && !inClass) {
                int end = i + 1;
                while (end < source.length() && Character.isJavaIdentifierPart(source.charAt(end))) {
                    end++;
                }
                return end;
            }
        }
        return -1;
    }
}
