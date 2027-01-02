/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.expressions;

import io.micronaut.core.type.Buildable;
import io.micronaut.context.expressions.AbstractEvaluatedExpression;
import io.micronaut.core.annotation.Generated;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.expressions.ExpressionEvaluationContext;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.expressions.context.ExpressionWithContext;
import io.micronaut.expressions.parser.CompoundEvaluatedExpressionParser;
import io.micronaut.expressions.parser.compilation.ExpressionCompilationContext;
import io.micronaut.expressions.parser.compilation.ExpressionVisitorContext;
import io.micronaut.expressions.parser.exception.ExpressionCompilationException;
import io.micronaut.expressions.parser.exception.ExpressionParsingException;
import io.micronaut.inject.processing.definition.OutputObjectDef;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.OriginatingElements;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.NullUnmarked;

import javax.lang.model.element.Modifier;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Writer for compile-time expressions.
 *
 * @author Sergey Gavrilov
 * @since 4.0.0
 */
@Internal
@NullUnmarked
public final class EvaluatedExpressionWriter implements Buildable<OutputObjectDef> {

    private static final Method DO_EVALUATE_METHOD
        = ReflectionUtils.getRequiredMethod(AbstractEvaluatedExpression.class, "doEvaluate", ExpressionEvaluationContext.class);

    private final ExpressionWithContext expressionMetadata;
    private final VisitorContext visitorContext;
    private final Element originatingElement;

    public EvaluatedExpressionWriter(ExpressionWithContext expressionMetadata,
                                     VisitorContext visitorContext,
                                     Element originatingElement) {
        this.visitorContext = visitorContext;
        this.expressionMetadata = expressionMetadata;
        this.originatingElement = originatingElement;
    }

    @Override
    public OutputObjectDef build() {
        String expressionClassName = expressionMetadata.expressionClassName();
        return new OutputObjectDef(
            generateClassDef(expressionClassName),
            null,
            OriginatingElements.of(originatingElement)
        );
    }

    private ClassDef generateClassDef(String expressionClassName) {
        return ClassDef.builder(expressionClassName)
            .synthetic()
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addAnnotation(Generated.class)
            .superclass(ClassTypeDef.of(AbstractEvaluatedExpression.class))
            .addMethod(MethodDef.constructor()
                .addModifiers(Modifier.PUBLIC)
                .addParameter(Object.class)
                .build((aThis, methodParameters) ->
                    aThis.superRef().invokeConstructor(methodParameters.get(0)))
            )
            .addMethod(MethodDef.override(DO_EVALUATE_METHOD)
                .build((aThis, methodParameters) -> {
                    var evaluationContextVar = methodParameters.get(0);
                    var owningContext = expressionMetadata.owningContext();
                    try {
                        try {
                            return compile(expressionMetadata.evaluationContext(), evaluationContextVar);
                        } catch (ExpressionCompilationException ex) {
                            if (owningContext == null) {
                                throw ex;
                            }
                            return compile(owningContext, evaluationContextVar);
                        }
                    } catch (ExpressionParsingException | ExpressionCompilationException ex) {
                        throw failCompilation(ex, expressionMetadata.annotationValue());
                    }
                }))

            .build();
    }

    private StatementDef compile(io.micronaut.expressions.context.ExpressionEvaluationContext evaluationContext,
                                 VariableDef evaluationContextVar) {
        List<StatementDef> statements = new ArrayList<>();
        ExpressionCompilationContext ctx = new ExpressionCompilationContext(
            new ExpressionVisitorContext(evaluationContext, visitorContext),
            evaluationContextVar,
            statements
        );
        statements.add(
            new CompoundEvaluatedExpressionParser(expressionMetadata.annotationValue())
                .parse()
                .compile(ctx)
                .returning()
        );
        return StatementDef.multi(statements);
    }

    private ProcessingException failCompilation(Throwable ex, Object initialAnnotationValue) {
        String strRepresentation = null;

        if (initialAnnotationValue instanceof String str) {
            strRepresentation = str;
        } else if (initialAnnotationValue instanceof String[] strArray) {
            strRepresentation = Arrays.toString(strArray);
        }

        String message = null;
        if (ex instanceof ExpressionParsingException parsingException) {
            message = "Failed to parse evaluated expression [" + strRepresentation + "]. " +
                "Cause: " + parsingException.getMessage();
        } else if (ex instanceof ExpressionCompilationException compilationException) {
            message = "Failed to compile evaluated expression [" + strRepresentation + "]. " +
                "Cause: " + compilationException.getMessage();
        }
        return new ProcessingException(originatingElement, message, ex);
    }

}
