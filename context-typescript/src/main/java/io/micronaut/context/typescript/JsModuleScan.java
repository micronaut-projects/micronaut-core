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
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Reads the JavaScript of a module as far as a patch of it needs: where its class and function declarations are,
 * and the members of each class. It reads tokens and no more of the grammar than that, which is enough to tell
 * where a declaration ends: strings, templates, regular expressions and comments are skipped as what they are.
 *
 * <p>Source it cannot follow to its end is refused with an {@link IllegalArgumentException}, and so is not patched.</p>
 */
@Internal
final class JsModuleScan {

    private static final String STATIC = "static";
    private static final String ASYNC = "async";
    private static final String THE_CLASS = "The class ";
    private static final String HAS_NO_BODY = " has no body";
    private static final String IS_NOT_CLOSED = " is not closed";
    // the words after which a slash starts a regular expression and does not divide
    private static final Set<String> BEFORE_EXPRESSION = Set.of("return", "typeof", "instanceof", "in", "of", "new", "delete", "void", "throw", "case", "do", "else",
        "yield", "await", "extends");
    // the words a condition in parentheses follows, after which a slash starts a regular expression
    private static final Set<String> BEFORE_CONDITION = Set.of("if", "while", "for", "with");
    // the words that may come before the name of a member, where they are not the name
    private static final Set<String> MODIFIERS = Set.of(STATIC, ASYNC, "get", "set", "accessor");
    private static final char IDENTIFIER = 'i';
    private static final char PUNCTUATOR = 'p';
    private static final char OTHER = 'x';
    private static final char END = 'e';

    private final String text;
    private final int limit;
    private int at;
    private boolean expression = true;
    private int start;
    private char type = END;
    private boolean privateName;
    // whether the last token was the dot a property is read with: the word after it is a name, whatever it is
    private boolean property;
    // whether the last token was a word a condition in parentheses follows
    private boolean condition;
    // where the parenthesis of such a condition closes
    private final Set<Integer> conditions = new HashSet<>();

    private JsModuleScan(String text, int from, int to) {
        this.text = text;
        this.at = from;
        this.limit = to;
    }

    /**
     * @param source The JavaScript of a module
     * @return Its class and function declarations that have a name, in the order they are written in
     */
    static List<Item> items(String source) {
        JsModuleScan scan = new JsModuleScan(source, 0, source.length());
        List<Item> items = new ArrayList<>();
        int depth = 0;
        String previous = "";
        int exported = -1;
        while (scan.next()) {
            String token = scan.token();
            if (scan.type == PUNCTUATOR) {
                depth += scan.opens() ? 1 : scan.closes() ? -1 : 0;
                if (depth < 0) {
                    throw new IllegalArgumentException("A bracket closes that was not opened, at " + scan.start);
                }
            } else if (scan.type == IDENTIFIER && depth == 0) {
                boolean first = previous.isEmpty() || previous.equals(";") || previous.equals("}");
                boolean declares = first || previous.equals("export") || previous.equals("default");
                if (first && token.equals("export")) {
                    exported = scan.start;
                } else if (declares && (token.equals("class") || token.equals("function") || token.equals(ASYNC))) {
                    int from = first ? scan.start : exported;
                    int keyword = scan.start;
                    int restore = scan.at;
                    boolean allowed = scan.expression;
                    Item item = token.equals("class") ? scan.classItem(from) : scan.functionItem(from, keyword, token.equals(ASYNC));
                    if (item != null) {
                        items.add(item);
                        previous = "}";
                        continue;
                    }
                    // a class or a function without a name, which nothing can be given in place of
                    scan.rewind(restore, allowed);
                }
            }
            previous = token;
        }
        if (depth != 0) {
            throw new IllegalArgumentException("A bracket is not closed");
        }
        return items;
    }

    /**
     * @param source JavaScript
     * @param from Where to start
     * @param to Where to end
     * @return The tokens of that part, each after a space: the same for two texts that differ in their comments and
     *     in how they are laid out
     */
    static String tokens(String source, int from, int to) {
        JsModuleScan scan = new JsModuleScan(source, from, to);
        StringBuilder tokens = new StringBuilder();
        while (scan.next()) {
            tokens.append(' ').append(scan.token());
        }
        return tokens.toString();
    }

    private String token() {
        return text.substring(start, at);
    }

    private boolean is(char punctuator) {
        return type == PUNCTUATOR && text.charAt(start) == punctuator;
    }

    private boolean opens() {
        return is('{') || is('(') || is('[');
    }

    private boolean closes() {
        return is('}') || is(')') || is(']');
    }

    // class Name [extends ...] { members }, after the word class: null where it has no name
    private @Nullable Item classItem(int from) {
        if (!next() || type != IDENTIFIER || token().equals("extends")) {
            return null;
        }
        String name = token();
        privateName = false;
        int depth = 0;
        while (true) {
            require(next(), THE_CLASS + name + HAS_NO_BODY);
            if (is('{') && depth == 0) {
                break;
            }
            depth += opens() ? 1 : closes() ? -1 : 0;
        }
        int body = start;
        List<Member> members = new ArrayList<>();
        while (true) {
            skipTrivia();
            int member = at;
            require(next(), THE_CLASS + name + IS_NOT_CLOSED);
            if (is('}')) {
                break;
            }
            if (is(';')) {
                continue;
            }
            members.add(member(member, name));
        }
        return new Item(true, name, from, at, body, List.copyOf(members), privateName);
    }

    // One member of a class, whose first token is read
    private Member member(int from, String className) {
        boolean isStatic = false;
        while (true) {
            if (type == IDENTIFIER && MODIFIERS.contains(token())) {
                String word = token();
                int restore = at;
                boolean allowed = expression;
                require(next(), THE_CLASS + className + IS_NOT_CLOSED);
                if (is('(') || is('=') || is(';') || is('}')) {
                    // the word is the name of the member
                    rewind(restore, allowed);
                    break;
                }
                if (word.equals(STATIC) && is('{')) {
                    skipBalanced();
                    return new Member(false, isStatic, "static {}", from, at);
                }
                isStatic |= word.equals(STATIC);
                continue;
            }
            if (is('*')) {
                require(next(), THE_CLASS + className + IS_NOT_CLOSED);
                continue;
            }
            break;
        }
        // the name: a word, a string, a number, or an expression in brackets
        if (is('[')) {
            skipBalanced();
        }
        int named = at;
        require(next(), THE_CLASS + className + IS_NOT_CLOSED);
        if (is('(')) {
            skipBalanced();
            require(next() && is('{'), "A method of the class " + className + HAS_NO_BODY);
            skipBalanced();
            String signature = tokens(text, from, named);
            return new Member(true, isStatic, signature, from, at);
        }
        // a field, to its semicolon or to the end of the class
        int depth = 0;
        int end = named;
        while (!(depth == 0 && (is(';') || is('}')))) {
            depth += opens() ? 1 : closes() ? -1 : 0;
            end = at;
            require(next(), THE_CLASS + className + IS_NOT_CLOSED);
        }
        if (is('}')) {
            // the brace closes the class, and is read again
            at = start;
            return new Member(false, isStatic, tokens(text, from, named), from, end);
        }
        return new Member(false, isStatic, tokens(text, from, named), from, at);
    }

    // [async] function [*] name(parameters) { body }, after its first word: null where it has no name
    private @Nullable Item functionItem(int from, int keyword, boolean async) {
        if (async && !(next() && type == IDENTIFIER && token().equals("function"))) {
            return null;
        }
        if (!next()) {
            return null;
        }
        if (is('*') && !next()) {
            return null;
        }
        if (type != IDENTIFIER) {
            return null;
        }
        String name = token();
        require(next() && is('('), "The function " + name + " has no parameters");
        skipBalanced();
        require(next() && is('{'), "The function " + name + HAS_NO_BODY);
        skipBalanced();
        return new Item(false, name, from, at, keyword, List.of(), false);
    }

    // From a bracket that was just read to the one that closes it
    private void skipBalanced() {
        int depth = 1;
        while (depth > 0) {
            require(next(), "A bracket is not closed");
            depth += opens() ? 1 : closes() ? -1 : 0;
        }
    }

    // Back to where a word ended that was read as the start of something it is not
    private void rewind(int to, boolean allowed) {
        at = to;
        expression = allowed;
        property = false;
        condition = false;
    }

    // Where the parenthesis closes that was opened before a place, or -1 where it is not closed
    private int closing(int from) {
        JsModuleScan scan = new JsModuleScan(text, from, limit);
        int depth = 1;
        while (depth > 0) {
            if (!scan.next()) {
                return -1;
            }
            depth += scan.opens() ? 1 : scan.closes() ? -1 : 0;
        }
        return scan.start;
    }

    private static void require(boolean condition, String otherwise) {
        if (!condition) {
            throw new IllegalArgumentException(otherwise);
        }
    }

    private void skipTrivia() {
        while (at < limit) {
            char c = text.charAt(at);
            if (Character.isWhitespace(c)) {
                at++;
            } else if (c == '/' && at + 1 < limit && text.charAt(at + 1) == '/') {
                int end = text.indexOf('\n', at);
                at = end < 0 || end > limit ? limit : end;
            } else if (c == '/' && at + 1 < limit && text.charAt(at + 1) == '*') {
                int end = text.indexOf("*/", at + 2);
                require(end >= 0 && end + 2 <= limit, "A comment is not closed");
                at = end + 2;
            } else {
                return;
            }
        }
    }

    // Reads the next token: false at the end
    private boolean next() {
        skipTrivia();
        start = at;
        if (at >= limit) {
            type = END;
            return false;
        }
        char c = text.charAt(at);
        if (Character.isJavaIdentifierStart(c) || c == '#' || c == '\\') {
            do {
                at++;
            } while (at < limit && (Character.isJavaIdentifierPart(text.charAt(at)) || text.charAt(at) == '\\'));
            type = IDENTIFIER;
            privateName |= c == '#';
            String word = token();
            // obj.in / 2 divides, and Symbol.for(key) is a call
            expression = !property && BEFORE_EXPRESSION.contains(word);
            condition = !property && (BEFORE_CONDITION.contains(word) || condition && word.equals("await"));
            property = false;
            return true;
        } else if (Character.isDigit(c) || c == '.' && at + 1 < limit && Character.isDigit(text.charAt(at + 1))) {
            at++;
            while (at < limit) {
                char d = text.charAt(at);
                boolean exponent = (d == '+' || d == '-') && (text.charAt(at - 1) == 'e' || text.charAt(at - 1) == 'E') && !text.startsWith("0x", start) && !text.startsWith("0X", start);
                if (!Character.isLetterOrDigit(d) && d != '.' && d != '_' && !exponent) {
                    break;
                }
                at++;
            }
            type = OTHER;
            expression = false;
        } else if (c == '"' || c == '\'') {
            at++;
            while (true) {
                require(at < limit && text.charAt(at) != '\n', "A string is not closed");
                char d = text.charAt(at++);
                if (d == '\\') {
                    at++;
                } else if (d == c) {
                    break;
                }
            }
            type = OTHER;
            expression = false;
        } else if (c == '`') {
            at++;
            template();
            type = OTHER;
            expression = false;
        } else if (c == '/' && expression) {
            at++;
            boolean set = false;
            while (true) {
                require(at < limit && text.charAt(at) != '\n', "A regular expression is not closed");
                char d = text.charAt(at++);
                if (d == '\\') {
                    at++;
                } else if (d == '[') {
                    set = true;
                } else if (d == ']') {
                    set = false;
                } else if (d == '/' && !set) {
                    break;
                }
            }
            while (at < limit && Character.isJavaIdentifierPart(text.charAt(at))) {
                at++;
            }
            type = OTHER;
            expression = false;
        } else {
            at++;
            if (c == '=' && at < limit && text.charAt(at) == '>') {
                at++;
            } else if ((c == '+' || c == '-') && at < limit && text.charAt(at) == c) {
                // an increment or a decrement, after which a slash divides where it follows a name
                at++;
                type = PUNCTUATOR;
                property = false;
                condition = false;
                return true;
            }
            type = PUNCTUATOR;
            if (c == '(' && condition) {
                conditions.add(closing(at));
            }
            // a statement follows the condition of an if or a loop, and a value is what any other parenthesis closes
            expression = c == ')' ? conditions.contains(start) : c != ']';
            // one dot, with or without a question mark before it: three spread what follows
            property = c == '.' && !(start > 0 && text.charAt(start - 1) == '.') && !(at < limit && text.charAt(at) == '.');
            condition = false;
            return true;
        }
        property = false;
        condition = false;
        require(at <= limit, "The source ends in the middle of a token");
        return true;
    }

    // The rest of a template, after its first backtick: what is between ${ and } is read as tokens
    private void template() {
        while (true) {
            require(at < limit, "A template is not closed");
            char d = text.charAt(at++);
            if (d == '\\') {
                at++;
            } else if (d == '`') {
                return;
            } else if (d == '$' && at < limit && text.charAt(at) == '{') {
                at++;
                int depth = 1;
                int outer = start;
                expression = true;
                while (depth > 0) {
                    require(next(), "A template is not closed");
                    depth += is('{') ? 1 : is('}') ? -1 : 0;
                }
                start = outer;
            }
        }
    }

    /**
     * A class or a function a module declares.
     *
     * @param isClass Whether it is a class
     * @param name Its name
     * @param start Where it starts, with what exports it
     * @param end Where it ends
     * @param body For a class, where the brace is that opens its body; for a function, where it starts without what
     *     exports it
     * @param members The members of a class
     * @param privateNames Whether a class has a name that starts with a hash
     */
    record Item(boolean isClass, String name, int start, int end, int body, List<Member> members, boolean privateNames) {
    }

    /**
     * A member of a class.
     *
     * @param method Whether it is a method or an accessor: what is not is a field, the constructor being a method
     * @param isStatic Whether it is static
     * @param signature What comes before its parameters or its value, as tokens: its name, with what says that it is
     *     static, asynchronous, a generator or an accessor
     * @param start Where it starts
     * @param end Where it ends
     */
    record Member(boolean method, boolean isStatic, String signature, int start, int end) {

        boolean isConstructor() {
            // the name as a word or as a string: both are the constructor of the class
            return method && (signature.equals(" constructor") || signature.equals(" \"constructor\"") || signature.equals(" 'constructor'"));
        }

        /**
         * @return Whether its name is an expression whose value may be another each time it is evaluated, or whose
         *     evaluation does something: a call, an assignment, an increment or a template
         */
        boolean isNamedByAnEvaluation() {
            if (!signature.contains(" [ ")) {
                return false;
            }
            for (String token : signature.split(" ")) {
                if (token.equals("(") || token.equals("=") || token.equals("++") || token.equals("--") || token.startsWith("`")) {
                    return true;
                }
            }
            return false;
        }
    }
}
