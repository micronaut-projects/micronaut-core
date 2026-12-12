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
package io.micronaut.expressions.util;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.expressions.EvaluatedExpressionReference;
import io.micronaut.expressions.context.DefaultExpressionCompilationContextFactory;
import io.micronaut.expressions.context.ExpressionEvaluationContext;
import io.micronaut.expressions.parser.CompoundEvaluatedExpressionParser;
import io.micronaut.expressions.parser.compilation.ExpressionVisitorContext;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Utility class for working with annotation metadata containing
 * evaluated expressions.
 *
 * @author Sergey Gavrilov
 * @since 4.0.0
 */
@Internal
public final class EvaluatedExpressionsUtils {

    /**
     * Evaluates the expression return type.
     *
     * @param visitorContext The visitor context
     * @param methodElement  The method element
     * @param reference      The expression reference
     * @return The resolved type
     * @since 4.3.0
     */
    public static ClassElement evaluateExpressionType(VisitorContext visitorContext,
                                                      MethodElement methodElement,
                                                      EvaluatedExpressionReference reference) {
        DefaultExpressionCompilationContextFactory factory = new DefaultExpressionCompilationContextFactory(visitorContext);
        ExpressionEvaluationContext context = factory.buildContextForMethod(reference, methodElement);
        String expression = (String) reference.annotationValue();
        return new CompoundEvaluatedExpressionParser(expression)
            .parse()
            .resolveClassElement(new ExpressionVisitorContext(context, visitorContext));
    }

    /**
     * Evaluates the expression return type.
     *
     * @param visitorContext The visitor context
     * @param thisElement    The this element
     * @param reference      The expression reference
     * @return The resolved type
     * @since 4.3.0
     */
    public static ClassElement evaluateExpressionType(VisitorContext visitorContext,
                                                      ClassElement thisElement,
                                                      EvaluatedExpressionReference reference) {
        DefaultExpressionCompilationContextFactory factory = new DefaultExpressionCompilationContextFactory(visitorContext);
        ExpressionEvaluationContext context = factory.buildContext(reference, thisElement);
        String expression = (String) reference.annotationValue();
        return new CompoundEvaluatedExpressionParser(expression)
            .parse()
            .resolveClassElement(new ExpressionVisitorContext(context, visitorContext));
    }

    /**
     * Finds evaluated expression references in provided annotation metadata,
     * including nested annotation values.
     *
     * @param annotationMetadata metadata to search references in
     * @return collection of expression references
     */
    public static Collection<EvaluatedExpressionReference> findEvaluatedExpressionReferences(AnnotationMetadata annotationMetadata) {
        if (annotationMetadata.isEmpty() || !annotationMetadata.hasEvaluatedExpressions()) {
            return List.of();
        }
        Set<EvaluatedExpressionReference> references = null;
        for (String annotationName : annotationMetadata.getAnnotationNames()) {
            AnnotationValue<?> annotation = annotationMetadata.getAnnotation(annotationName);
            if (annotation != null) {
                references = collectEvaluatedExpressionReferences(annotation, references);
            }
        }
        for (String stereotypeName : annotationMetadata.getStereotypeAnnotationNames()) {
            AnnotationValue<?> annotation = annotationMetadata.getAnnotation(stereotypeName);
            if (annotation != null) {
                references = collectEvaluatedExpressionReferences(annotation, references);
            }
        }
        return references == null ? List.of() : new ArrayList<>(references);
    }

    @Nullable
    private static Set<EvaluatedExpressionReference> collectEvaluatedExpressionReferences(AnnotationValue<?> annotationValue,
                                                                                          @Nullable Set<EvaluatedExpressionReference> result) {
        for (Object value : annotationValue.getValues().values()) {
            if (value instanceof EvaluatedExpressionReference ref) {
                if (result == null) {
                    result = new LinkedHashSet<>(4);
                }
                result.add(ref);
            } else if (value instanceof AnnotationValue<?> nested) {
                result = collectEvaluatedExpressionReferences(nested, result);
            } else if (value instanceof @Nullable AnnotationValue<?>[] nestedArray) {
                for (AnnotationValue<?> nested : nestedArray) {
                    // programmatic metadata can leave a slot of the array empty
                    //noinspection ConstantValue
                    if (nested != null) {
                        result = collectEvaluatedExpressionReferences(nested, result);
                    }
                }
            } else if (value instanceof Iterable<?> iterable) {
                for (Object nextValue : iterable) {
                    if (nextValue instanceof AnnotationValue<?> nested) {
                        result = collectEvaluatedExpressionReferences(nested, result);
                    }
                }
            }
        }
        return result;
    }
}
