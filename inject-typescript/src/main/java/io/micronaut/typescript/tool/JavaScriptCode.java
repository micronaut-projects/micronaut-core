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
package io.micronaut.typescript.tool;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Deque;
import java.util.Set;

/**
 * The JavaScript of a file of an npm package, read as tokens far enough to tell code from strings, templates, comments
 * and regular expressions. It gives the source without its comments, says what of it is text and no code, and says of each
 * call of {@code require} whether the file may never make it.
 *
 * <p>A file is read to its end whatever it holds. Where a quote, a backtick or a slash does not start something that
 * ends, it is taken as code, so that what follows it is still read.</p>
 */
final class JavaScriptCode {

    // after one of these words a slash starts a regular expression and a brace an object, and after any other word
    // a slash divides and a brace opens a block
    private static final Set<String> BEFORE_EXPRESSION = Set.of("return", "typeof", "case", "in", "of", "delete", "void", "throw", "new", "yield", "await",
        "instanceof");
    // after one of these a slash starts a regular expression too, and a brace opens a block
    private static final Set<String> BEFORE_STATEMENT = Set.of("else", "do");
    // what follows the parentheses after one of these words may not run
    private static final Set<String> CONDITIONS = Set.of("if", "while", "for");
    private static final String REQUIRE = "require";
    private static final String ELSE = "else";
    private static final int LONGEST_WORD = 10;
    // a brace that is open: of a block, of an object, or of the code of a template. The lowest bit says whether what
    // the brace is in may not run.
    private static final int BLOCK = 0;
    private static final int OBJECT = 2;
    private static final int TEMPLATE = 4;
    // what was read last: a name or a number, or the end of a statement
    private static final char OPERAND = 'a';
    private static final char STATEMENT = ';';

    private final String text;
    private final BitSet quoted;
    private final BitSet guarded;

    private JavaScriptCode(String text, BitSet quoted, BitSet guarded) {
        this.text = text;
        this.quoted = quoted;
        this.guarded = guarded;
    }

    /**
     * @return The source with a space in place of each character of a comment, so that what is found in it is at the
     *     same place in the source
     */
    String text() {
        return text;
    }

    /**
     * @param offset A place in the source
     * @return Whether it is in a string, in the text of a template or in a regular expression, where a word is no code
     */
    boolean isQuoted(int offset) {
        return quoted.get(offset);
    }

    /**
     * @param offset Where the word {@code require} of a call is
     * @return Whether the call is in a block, as the body of a function, an {@code if} or a {@code try}, or follows
     *     a condition of its statement, so that the file may never make it or may catch what it throws
     */
    boolean isGuarded(int offset) {
        return guarded.get(offset);
    }

    /**
     * @param source The JavaScript of a file
     * @return What was read of it
     */
    static JavaScriptCode read(String source) {
        int length = source.length();
        char[] text = source.toCharArray();
        BitSet quoted = new BitSet();
        BitSet guarded = new BitSet();
        // the braces that are open, the innermost first
        Deque<Integer> braces = new ArrayDeque<>();
        int blocks = 0;
        int parentheses = 0;
        // whether what follows in the statement may not run, and the parentheses of a condition that say so once
        // they close
        boolean conditional = false;
        // where what may not run began, and where the last token of code is
        int conditionalAt = -1;
        int lastAt = -1;
        int condition = -1;
        boolean conditionWord = false;
        boolean arrow = false;
        // the last character and the last word of code, which say what a slash and a brace are
        char last = STATEMENT;
        String lastWord = "";
        int i = 0;
        while (i < length) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) {
                // A line that ends a statement without a semicolon ends what may not run, where code was read after
                // the condition and the next line starts a statement of its own: if (x) y()\nrequire("z")
                if (c == '\n' && conditional && parentheses == 0 && lastAt > conditionalAt && endsStatement(last, lastWord) && startsStatement(source, i + 1)) {
                    conditional = false;
                }
                i++;
                continue;
            }
            char next = i + 1 < length ? source.charAt(i + 1) : 0;
            if (c == '/' && (next == '/' || next == '*')) {
                int end = next == '/' ? endOfLine(source, i) : endOfComment(source, i);
                for (int j = i; j < end; j++) {
                    if (text[j] != '\n' && text[j] != '\r') {
                        text[j] = ' ';
                    }
                }
                i = end;
                continue;
            }
            boolean wasConditional = conditional;
            boolean afterConditionWord = conditionWord;
            boolean afterArrow = arrow;
            conditionWord = false;
            arrow = false;
            if (c == '\'' || c == '"') {
                int end = endOfString(source, i, c);
                if (end > 0) {
                    quoted.set(i, end);
                    i = end;
                    last = c;
                    lastWord = "";
                    lastAt = i - 1;
                    continue;
                }
            } else if (c == '`' || (c == '}' && !braces.isEmpty() && braces.peek() >= TEMPLATE)) {
                int end = endOfTemplateText(source, i + 1);
                if (end > 0) {
                    quoted.set(i, end);
                    if (c == '}') {
                        // the end of the code of a template: its text goes on
                        conditional = (braces.pop() & 1) != 0;
                    }
                    if (source.charAt(end - 1) == '{') {
                        // the code of the template, which ends at the brace that closes it
                        braces.push(TEMPLATE | (conditional ? 1 : 0));
                        last = '{';
                    } else {
                        last = '`';
                    }
                    lastWord = "";
                    i = end;
                    lastAt = i - 1;
                    continue;
                }
            } else if (c == '/' && startsExpression(last, lastWord)) {
                int end = endOfRegularExpression(source, i);
                if (end > 0) {
                    quoted.set(i, end);
                    i = end;
                    last = '/';
                    lastWord = "";
                    lastAt = i - 1;
                    continue;
                }
            } else if (Character.isJavaIdentifierStart(c)) {
                int end = i + 1;
                while (end < length && Character.isJavaIdentifierPart(source.charAt(end))) {
                    end++;
                }
                // a word after a dot is the name of a property, whatever the word
                String word = last == '.' || end - i > LONGEST_WORD ? "" : source.substring(i, end);
                if (word.equals(REQUIRE)) {
                    if (blocks > 0 || conditional) {
                        guarded.set(i);
                    }
                } else if (word.equals(ELSE)) {
                    conditional = true;
                    conditionalAt = end - 1;
                } else {
                    conditionWord = CONDITIONS.contains(word);
                }
                last = OPERAND;
                lastWord = word;
                i = end;
                lastAt = conditionalAt == end - 1 ? lastAt : end - 1;
                continue;
            } else if ((c == '+' || c == '-') && next == c) {
                // after a name or a closing bracket it counts the name up or down, and a slash after it divides
                if (startsExpression(last, lastWord)) {
                    last = c;
                    lastWord = "";
                }
                i += 2;
                lastAt = i - 1;
                continue;
            }
            char read = c;
            switch (c) {
                case '{' -> {
                    boolean block = afterArrow || opensBlock(last, lastWord);
                    braces.push((block ? BLOCK : OBJECT) | (conditional ? 1 : 0));
                    if (block) {
                        blocks++;
                        conditional = false;
                    }
                }
                case '}' -> {
                    if (!braces.isEmpty()) {
                        int brace = braces.pop();
                        if (brace < OBJECT) {
                            blocks--;
                            conditional = false;
                            // a statement may follow, and so may a regular expression
                            read = STATEMENT;
                        } else {
                            conditional = (brace & 1) != 0;
                        }
                    }
                }
                case ';' -> conditional = false;
                case '(' -> {
                    if (afterConditionWord) {
                        condition = parentheses;
                    }
                    parentheses++;
                }
                case ')' -> {
                    parentheses--;
                    if (parentheses == condition) {
                        conditional = true;
                        condition = -1;
                    }
                }
                // a ? b : c and a ?? b, and not a?.b
                case '?' -> conditional = conditional || next != '.' || (i + 2 < length && Character.isDigit(source.charAt(i + 2)));
                case '&', '|' -> conditional = conditional || next == c;
                case '>' -> {
                    // the body of an arrow function, which runs when the function is called
                    arrow = last == '=' && source.charAt(i - 1) == '=';
                    conditional = conditional || arrow;
                }
                default -> {
                }
            }
            last = Character.isDigit(read) ? OPERAND : read;
            lastWord = "";
            if (conditional && !wasConditional) {
                conditionalAt = i;
            } else {
                lastAt = i;
            }
            i++;
        }
        return new JavaScriptCode(new String(text), quoted, guarded);
    }

    // Whether the last token can end a statement where the line ends: a name, a literal or a closing bracket
    private static boolean endsStatement(char last, String lastWord) {
        if (last == OPERAND) {
            return !BEFORE_EXPRESSION.contains(lastWord) || lastWord.equals("return");
        }
        return last == ')' || last == ']' || last == '}' || last == '\'' || last == '"' || last == '`' || last == '/';
    }

    // Whether what follows a place, past white space, starts a statement and goes on with none: a name or a string
    private static boolean startsStatement(String source, int from) {
        for (int i = from; i < source.length(); i++) {
            char c = source.charAt(i);
            if (!Character.isWhitespace(c)) {
                return Character.isJavaIdentifierStart(c) || c == '\'' || c == '"';
            }
        }
        return false;
    }

    // Whether a brace opens a block and not an object: after the parentheses of a function or a condition, after a
    // word that is no operator, and where a statement starts
    private static boolean opensBlock(char last, String lastWord) {
        if (last == OPERAND) {
            return !BEFORE_EXPRESSION.contains(lastWord);
        }
        return last == ')' || last == STATEMENT || last == '{';
    }

    // A slash starts a regular expression where an expression may start: after an operator, an opening bracket, or
    // a word such as return. After a name, a number or a closing bracket it divides.
    private static boolean startsExpression(char last, String lastWord) {
        if (last == OPERAND) {
            return BEFORE_EXPRESSION.contains(lastWord) || BEFORE_STATEMENT.contains(lastWord);
        }
        return last != ')' && last != ']' && last != '}' && last != '`' && last != '\'' && last != '"' && last != '/';
    }

    private static int endOfLine(String source, int from) {
        for (int i = from; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\n' || c == '\r' || c == '\u2028' || c == '\u2029') {
                return i;
            }
        }
        return source.length();
    }

    // The index after a comment between /* and */, which a file that does not close it ends
    private static int endOfComment(String source, int start) {
        int end = source.indexOf("*/", start + 2);
        return end < 0 ? source.length() : end + 2;
    }

    // The index after the quote that closes a string, or -1 if the line ends first
    private static int endOfString(String source, int start, char quote) {
        for (int i = start + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\') {
                i++;
                // a line that goes on in the next one
                if (i + 1 < source.length() && source.charAt(i) == '\r' && source.charAt(i + 1) == '\n') {
                    i++;
                }
            } else if (c == quote) {
                return i + 1;
            } else if (c == '\n' || c == '\r') {
                return -1;
            }
        }
        return -1;
    }

    // The index after the backtick that closes the text of a template, or after the brace that opens code in it, or -1
    // if the file ends first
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
            } else if (c == '\n' || c == '\r') {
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
