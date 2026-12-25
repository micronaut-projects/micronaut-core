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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the propagated context of a call to each of its functions across what they wait for. What follows an
 * {@code await} is a job of the engine, which runs it inside whichever call settled what was awaited: without more,
 * a function that awaits a promise another request made goes on with that request's context, and a context that
 * advice set around one method is not that method's after its first {@code await}.
 *
 * <p>A function that waits is written to keep the context it was called with, to bring it back each time it goes on,
 * and to let go of it each time it waits and when it ends, as a coroutine does. {@code await x} is emitted as</p>
 * <pre>{@code
 * __micronautValue(await __micronautValue(x, B && (B = B())), B = __micronautResume(C))
 * }</pre>
 * <p>where {@code C} is what {@code __micronautContext()} answered as the function began, and {@code B} is what the
 * function has to call to let go of a context it brought back, if it had to bring one back: where the thread has the
 * context already, which is the case unless calls are interleaved, nothing is bound and nothing let go.
 * {@code __micronautValue} answers its first argument, and is there for the order the two are evaluated in. The same
 * is written around a {@code yield} of an asynchronous generator, around the body of a {@code for await}, after
 * such a loop whichever way the function leaves it, around what an asynchronous generator returns, and where a {@code catch} or a {@code finally} begins, which a
 * function reaches from an await that failed. A function that awaits nothing is left as it is.</p>
 *
 * <p>What a {@code for await} reads is asked for its turns by the engine while the function waits, with nothing brought
 * back. The generator it reads keeps the context its first turn is asked for with, so {@code __micronautTurns(x, ..., C)}
 * is written around what is read, which has each turn asked for with {@code C}. A {@code yield*} is written the same.</p>
 *
 * <p>The change is made to the copy of the sources the JavaScript is emitted from. Everything is put in on the line
 * of its place, so every line stays the line it was.</p>
 */
@Internal
final class ContextAwaits {

    /** The function of the run time that answers the context of the call. */
    static final String CONTEXT = "__micronautContext";
    /** The function of the run time that brings a context back, and answers what lets go of it. */
    static final String RESUME = "__micronautResume";
    /** The function of the run time that answers its first argument. */
    static final String VALUE = "__micronautValue";
    /** The function of the run time that has what is read turn by turn asked for its turns with a context. */
    static final String TURNS = "__micronautTurns";

    private static final String EXPRESSION_FIELD = "expression";

    private static final String KEPT = "__micronautC";
    private static final String BOUND = "__micronautB";
    private static final String DECLARE = "const " + KEPT + "=" + CONTEXT + "();let " + BOUND + ";try{";
    private static final String FINALLY = "}finally{";
    private static final String END = FINALLY + BOUND + "&&" + BOUND + "()}";
    private static final String LET_GO = BOUND + "&&(" + BOUND + "=" + BOUND + "())";
    private static final String BRING_BACK = BOUND + "=" + RESUME + "(" + KEPT + ")";
    private static final String BACK_UNLESS_HELD = BOUND + "||(" + BRING_BACK + ");";
    private static final String THEN_LET_GO = "," + LET_GO + ")";
    private static final String TURNS_WITH_CONTEXT = "," + LET_GO + "," + KEPT + ")";
    private static final Set<String> FUNCTIONS = Set.of("FunctionDeclaration", "FunctionExpression", "ArrowFunction", "MethodDeclaration", "Constructor",
        "GetAccessor", "SetAccessor", "ClassStaticBlockDeclaration");
    // outermost first, of what is put around the same text
    private static final int FUNCTION = -1;
    private static final int BODY = 0;
    private static final int STATEMENT = 1;
    private static final int OPERAND = 1;
    private static final int EXPRESSION = 3;

    private ContextAwaits() {
    }

    /**
     * @param parsed The sources as the compiler parsed them
     * @param files The files to emit JavaScript for
     * @return What is put around places of each file that has a function that waits, by the file
     */
    static Map<String, List<Wrap>> wraps(List<TscSourceFile> parsed, Set<String> files) {
        Map<String, List<Wrap>> all = new LinkedHashMap<>();
        for (TscSourceFile file : parsed) {
            if (files.contains(file.fileName())) {
                List<Wrap> wraps = wraps(file);
                if (!wraps.isEmpty()) {
                    all.put(file.fileName(), wraps);
                }
            }
        }
        return all;
    }

    private static List<Wrap> wraps(TscSourceFile file) {
        List<Wrap> wraps = new ArrayList<>();
        // the functions that wait, and the try statements of each
        Set<Integer> waiting = new HashSet<>();
        for (int node = 1; node < file.nodeCount(); node++) {
            int function;
            if (file.is(node, "AwaitExpression")) {
                int operand = file.child(node, EXPRESSION_FIELD);
                function = operand == 0 ? 0 : function(file, node);
                if (function != 0) {
                    wraps.add(new Wrap(start(file, node), file.end(node), VALUE + "(", "," + BRING_BACK + ")", EXPRESSION));
                    wraps.add(new Wrap(start(file, operand), file.end(operand), VALUE + "(", THEN_LET_GO, OPERAND));
                }
            } else if (file.is(node, "YieldExpression")) {
                function = function(file, node);
                if (function == 0 || !asynchronous(file, function)) {
                    // a generator that is not asynchronous is run by whoever reads it, on their own time
                    continue;
                }
                int operand = file.child(node, EXPRESSION_FIELD);
                if (operand == 0) {
                    wraps.add(new Wrap(start(file, node), file.end(node), VALUE + "(", " (" + LET_GO + ",void 0)," + BRING_BACK + ")", EXPRESSION));
                } else {
                    wraps.add(new Wrap(start(file, node), file.end(node), VALUE + "(", "," + BRING_BACK + ")", EXPRESSION));
                    wraps.add(file.child(node, "asteriskToken") == 0
                        ? new Wrap(start(file, operand), file.end(operand), VALUE + "(", THEN_LET_GO, OPERAND)
                        : new Wrap(start(file, operand), file.end(operand), TURNS + "(", TURNS_WITH_CONTEXT, OPERAND));
                }
            } else if (file.is(node, "ForOfStatement") && file.child(node, "awaitModifier") != 0) {
                function = function(file, node);
                int iterated = file.child(node, EXPRESSION_FIELD);
                int body = file.child(node, "statement");
                if (function == 0 || iterated == 0 || body == 0) {
                    continue;
                }
                // the loop awaits before each turn and as it ends: nothing is held while it does, and each turn
                // begins by bringing the context back and ends by letting go of it
                wraps.add(new Wrap(start(file, iterated), file.end(iterated), TURNS + "(", TURNS_WITH_CONTEXT, OPERAND));
                String turn = BACK_UNLESS_HELD + "try{";
                String turned = FINALLY + LET_GO + "}";
                if (file.is(body, "Block")) {
                    wraps.add(new Wrap(start(file, body) + 1, file.end(body) - 1, turn, turned, BODY));
                } else {
                    wraps.add(new Wrap(start(file, body), file.end(body), "{" + turn, turned + "}", BODY));
                }
                // What follows has the context again, wherever that is: a turn may go on with a loop around this one,
                // or leave it. A label belongs to the loop it is written before, and stays before it.
                int statement = node;
                while (file.is(file.parent(statement), "LabeledStatement")) {
                    statement = file.parent(statement);
                }
                wraps.add(new Wrap(start(file, statement), file.end(statement), "try{", FINALLY + BACK_UNLESS_HELD + "}", STATEMENT));
            } else {
                continue;
            }
            if (function != 0) {
                waiting.add(function);
            }
        }
        for (int function : waiting) {
            int body = file.child(function, "body");
            if (body == 0) {
                continue;
            }
            if (file.is(body, "Block")) {
                wraps.add(new Wrap(start(file, body) + 1, file.end(body) - 1, DECLARE, END, FUNCTION));
            } else {
                // an arrow whose body is an expression
                wraps.add(new Wrap(start(file, body), file.end(body), "{" + DECLARE + "return (", ")" + END + "}", FUNCTION));
            }
        }
        for (int node = 1; node < file.nodeCount(); node++) {
            if (file.is(node, "ReturnStatement") && file.child(node, EXPRESSION_FIELD) != 0) {
                int function = function(file, node);
                if (waiting.contains(function) && asynchronous(file, function) && file.child(function, "asteriskToken") != 0) {
                    // an asynchronous generator waits for what it returns, before it ends
                    int returned = file.child(node, EXPRESSION_FIELD);
                    wraps.add(new Wrap(start(file, returned), file.end(returned), VALUE + "(", THEN_LET_GO, OPERAND));
                }
            } else if (file.is(node, "TryStatement") && waiting.contains(function(file, node))) {
                // a catch and a finally are reached from an await that failed, with nothing brought back
                int clause = file.child(node, "catchClause");
                int caught = clause == 0 ? 0 : file.child(clause, "block");
                int last = file.child(node, "finallyBlock");
                for (int block : new int[] {caught, last}) {
                    if (block != 0) {
                        int inside = start(file, block) + 1;
                        wraps.add(new Wrap(inside, inside, BACK_UNLESS_HELD, "", BODY));
                    }
                }
            }
        }
        return wraps;
    }

    private static int start(TscSourceFile file, int node) {
        return JavaAnnotationDecorators.tokenStart(file.text(), file.pos(node), file.end(node));
    }

    // the function a place is in, 0 for none: the top of a module awaits for no call
    private static int function(TscSourceFile file, int node) {
        for (int parent = file.parent(node); parent > 0; parent = file.parent(parent)) {
            if (FUNCTIONS.contains(file.kindName(parent))) {
                return parent;
            }
        }
        return 0;
    }

    private static boolean asynchronous(TscSourceFile file, int function) {
        for (int modifier : file.list(function, "modifiers")) {
            if (file.is(modifier, "AsyncKeyword")) {
                return true;
            }
        }
        return false;
    }
}
