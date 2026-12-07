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
package io.micronaut.python.processing.stub;

import io.micronaut.core.annotation.Internal;
import io.micronaut.python.processing.staticcompile.Ir;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Structural predicates over lowered static-compilation {@link Ir} trees.
 *
 * @since 5.3.1
 */
@Internal
public final class StubIrInspector {

    private StubIrInspector() {
    }

    /**
     * Whether a compiled body reads at least one fixed attribute ({@link Ir.SelfProperty#fixed()}).
     *
     * @param body The compiled body
     * @return {@code true} if any expression in the body is a fixed self-property read
     */
    public static boolean hasFixedPropertyRead(Ir.CompiledBody body) {
        return hasFixedInStatement(body.body());
    }

    private static boolean hasFixedInStatement(Ir.@Nullable Statement statement) {
        if (statement == null) {
            return false;
        }
        return switch (statement) {
            case Ir.Body body -> hasFixedInStatements(body.statements());
            case Ir.Local local -> hasFixedInExpression(local.value());
            case Ir.Assign assign -> hasFixedInExpression(assign.value());
            case Ir.PutSelf putSelf -> hasFixedInExpression(putSelf.value());
            case Ir.If ifStmt -> hasFixedInExpression(ifStmt.test())
                || hasFixedInStatement(ifStmt.then())
                || hasFixedInStatement(ifStmt.orElse());
            case Ir.Return returnStmt -> hasFixedInExpression(returnStmt.value());
            case Ir.While whileStmt -> hasFixedInExpression(whileStmt.test())
                || hasFixedInStatement(whileStmt.body());
            case Ir.ForRange forRange -> hasFixedInExpression(forRange.start())
                || hasFixedInExpression(forRange.stop())
                || hasFixedInExpression(forRange.step())
                || hasFixedInStatement(forRange.body());
            case Ir.ForEach forEach -> hasFixedInExpression(forEach.iterable())
                || hasFixedInStatement(forEach.body());
            case Ir.Break ignored -> false;
            case Ir.Continue ignored -> false;
            case Ir.Throw throwStmt -> hasFixedInExpression(throwStmt.exception());
            case Ir.Try tryStmt -> {
                if (hasFixedInStatement(tryStmt.body())) {
                    yield true;
                }
                for (Ir.Catch catchClause : tryStmt.catches()) {
                    if (hasFixedInStatement(catchClause.body())) {
                        yield true;
                    }
                }
                yield hasFixedInStatement(tryStmt.finallyBody());
            }
            case Ir.Eval eval -> hasFixedInExpression(eval.expression());
        };
    }

    private static boolean hasFixedInStatements(List<Ir.Statement> statements) {
        for (Ir.Statement statement : statements) {
            if (hasFixedInStatement(statement)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasFixedInExpressions(List<Ir.Expression> expressions) {
        for (Ir.Expression expression : expressions) {
            if (hasFixedInExpression(expression)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasFixedInExpression(Ir.@Nullable Expression expression) {
        if (expression == null) {
            return false;
        }
        return switch (expression) {
            case Ir.SelfProperty selfProperty -> selfProperty.fixed();
            case Ir.Const ignored -> false;
            case Ir.Param ignored -> false;
            case Ir.LocalRef ignored -> false;
            case Ir.ModuleAttribute ignored -> false;
            case Ir.StaticField ignored -> false;
            case Ir.InvokeJava invokeJava -> hasFixedInExpression(invokeJava.receiver())
                || hasFixedInExpressions(invokeJava.arguments());
            case Ir.InvokeSibling invokeSibling -> hasFixedInExpressions(invokeSibling.arguments());
            case Ir.InvokePython invokePython -> hasFixedInExpression(invokePython.receiver())
                || hasFixedInExpressions(invokePython.arguments());
            case Ir.PythonMember pythonMember -> hasFixedInExpression(pythonMember.receiver());
            case Ir.NewJava newJava -> hasFixedInExpressions(newJava.arguments());
            case Ir.NewPythonException newEx -> hasFixedInExpressions(newEx.arguments());
            case Ir.Field field -> hasFixedInExpression(field.receiver());
            case Ir.Binary binary -> hasFixedInExpression(binary.left())
                || hasFixedInExpression(binary.right());
            case Ir.Unary unary -> hasFixedInExpression(unary.operand());
            case Ir.Compare compare -> hasFixedInExpression(compare.left())
                || hasFixedInExpression(compare.right());
            case Ir.And and -> hasFixedInExpression(and.left())
                || hasFixedInExpression(and.right());
            case Ir.Or or -> hasFixedInExpression(or.left())
                || hasFixedInExpression(or.right());
            case Ir.Conditional conditional -> hasFixedInExpression(conditional.test())
                || hasFixedInExpression(conditional.then())
                || hasFixedInExpression(conditional.orElse());
            case Ir.Truthy truthy -> hasFixedInExpression(truthy.operand());
            case Ir.StrJoin strJoin -> hasFixedInExpressions(strJoin.parts());
            case Ir.Helper helper -> hasFixedInExpressions(helper.arguments());
            case Ir.Cast cast -> hasFixedInExpression(cast.operand());
        };
    }
}
