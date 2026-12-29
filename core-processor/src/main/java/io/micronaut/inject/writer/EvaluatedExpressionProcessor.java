/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.inject.writer;

import io.micronaut.core.type.Buildable;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.BuildTimeInit;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.expressions.EvaluatedExpressionReference;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.expressions.EvaluatedExpressionWriter;
import io.micronaut.expressions.context.DefaultExpressionCompilationContextFactory;
import io.micronaut.expressions.context.ExpressionEvaluationContext;
import io.micronaut.expressions.context.ExpressionWithContext;
import io.micronaut.expressions.context.ExtensibleExpressionEvaluationContext;
import io.micronaut.expressions.util.EvaluatedExpressionsUtils;
import io.micronaut.inject.annotation.EvaluatedExpressionClassNames;
import io.micronaut.inject.processing.definition.OutputObjectDef;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Internal utility class for writing annotation metadata with evaluated expressions.
 */
@Internal
public final class EvaluatedExpressionProcessor implements Buildable<List<OutputObjectDef>> {
    private static final Set<String> WRITTEN_CLASSES = new HashSet<>();

    private final Collection<ExpressionWithContext> evaluatedExpressions = new ArrayList<>(2);
    private final DefaultExpressionCompilationContextFactory expressionCompilationContextFactory;
    private final VisitorContext visitorContext;
    private final Element originatingElement;

    /**
     * Default constructor.
     * @param visitorContext The visitor context
     * @param originatingElement The originating element
     */
    public EvaluatedExpressionProcessor(
        VisitorContext visitorContext,
        Element originatingElement) {
        this.visitorContext = visitorContext;
        this.expressionCompilationContextFactory = new DefaultExpressionCompilationContextFactory(visitorContext);
        this.originatingElement = originatingElement;
    }

    /**
     * Reset after processing.
     */
    public static void reset() {
        DefaultExpressionCompilationContextFactory.reset();
        // the processor classloader outlives a single compilation in a Gradle daemon; without this
        // a later compilation needing the same expression class name would skip generating it
        WRITTEN_CLASSES.clear();
        EvaluatedExpressionClassNames.reset();
    }

    /**
     * Process evaluated expression contained within annotation metadata.
     * @param annotationMetadata The annotation metadata
     * @param thisElement If the expressino is evaluated in a non-static context, this type represents {@code this}
     */
    public void processEvaluatedExpressions(AnnotationMetadata annotationMetadata, @Nullable ClassElement thisElement) {
        if (annotationMetadata instanceof AnnotationMetadataHierarchy) {
            annotationMetadata = annotationMetadata.getDeclaredMetadata();
        }
        if (annotationMetadata.isEmpty() || !annotationMetadata.hasEvaluatedExpressions()) {
            return;
        }
        addExpressions(annotationMetadata, thisElement, null);
    }

    private void addExpressions(AnnotationMetadata annotationMetadata, @Nullable ClassElement thisElement, @Nullable ClassElement owningType) {
        Collection<EvaluatedExpressionReference> expressionReferences =
            EvaluatedExpressionsUtils.findEvaluatedExpressionReferences(annotationMetadata);

        for (EvaluatedExpressionReference expressionReference : expressionReferences) {
            ExpressionEvaluationContext evaluationContext = expressionCompilationContextFactory.buildContext(expressionReference, thisElement);
            ExpressionEvaluationContext owningContext = owningType == null ? null
                : expressionCompilationContextFactory.buildContext(expressionReference, owningType);
            addExpression(new ExpressionWithContext(expressionReference, evaluationContext, owningContext));
        }
    }

    public void processEvaluatedExpressions(MethodElement methodElement) {
        boolean hasThis = !methodElement.isStatic() && !(methodElement instanceof ConstructorElement);
        // every class inheriting the method shares the class of the expression, so this is the declaring type there.
        // An expression that needs a member only the inheriting class has is compiled against that class instead
        ClassElement owningType = hasThis && !methodElement.getOwningType().getName().equals(methodElement.getDeclaringType().getName())
            ? methodElement.getOwningType() : null;
        AnnotationMetadata methodMetadata = methodElement.getMethodAnnotationMetadata();
        if (!methodMetadata.isEmpty() && methodMetadata.hasEvaluatedExpressions()) {
            Collection<EvaluatedExpressionReference> expressionReferences =
                EvaluatedExpressionsUtils.findEvaluatedExpressionReferences(methodMetadata);

            for (EvaluatedExpressionReference expression : expressionReferences) {
                ExpressionEvaluationContext evaluationContext = expressionCompilationContextFactory.buildContextForMethod(expression, methodElement);
                ExpressionEvaluationContext owningContext = owningType != null
                    && evaluationContext instanceof ExtensibleExpressionEvaluationContext extensible ? extensible.withThis(owningType) : null;
                addExpression(new ExpressionWithContext(expression, evaluationContext, owningContext));
            }
        }

        ParameterElement[] parameters = methodElement.getParameters();
        if (parameters.length > 0) {
            ClassElement resolvedThis = hasThis ? methodElement.getDeclaringType() : null;
            for (ParameterElement parameter : parameters) {
                AnnotationMetadata parameterMetadata = parameter.getAnnotationMetadata();
                if (parameterMetadata instanceof AnnotationMetadataHierarchy) {
                    parameterMetadata = parameterMetadata.getDeclaredMetadata();
                }
                if (!parameterMetadata.isEmpty() && parameterMetadata.hasEvaluatedExpressions()) {
                    addExpressions(parameterMetadata, resolvedThis, owningType);
                }
            }
        }
    }

    private void addExpression(ExpressionWithContext ee) {
        if (!evaluatedExpressions.contains(ee)) {
            evaluatedExpressions.add(ee);
        }
    }

    public Collection<ExpressionWithContext> getEvaluatedExpressions() {
        return evaluatedExpressions;
    }

    @Override
    public List<OutputObjectDef> build() {
        Collection<ExpressionWithContext> expressions = getEvaluatedExpressions();
        List<OutputObjectDef> classes = new ArrayList<>(expressions.size());
        for (ExpressionWithContext expression : expressions) {
            String expressionClassName = expression.expressionClassName();
            if (WRITTEN_CLASSES.add(expressionClassName) && !isOnClasspath(expressionClassName)) {
                EvaluatedExpressionWriter writer = new EvaluatedExpressionWriter(
                    expression,
                    visitorContext,
                    originatingElement
                );
                classes.add(writer.build());
            }
        }
        return classes;
    }

    /**
     * Whether the class of an expression declared by an element read from a class file is found: the compilation of
     * the class declaring the element wrote it, and a class of that name holds the same expression. One written by a
     * version that numbered the expression classes is not found, and is written as before.
     *
     * @param expressionClassName The name of the expression class
     * @return Whether it is found
     */
    private boolean isOnClasspath(String expressionClassName) {
        return EvaluatedExpressionClassNames.isReadFromClassFile(expressionClassName)
            && visitorContext.getClassElement(expressionClassName).isPresent();
    }

    public boolean hasEvaluatedExpressions() {
        return !this.evaluatedExpressions.isEmpty();
    }

    public void registerExpressionForBuildTimeInit(ClassDef.ClassDefBuilder classDefBuilder) {
        String[] expressionClassNames = getEvaluatedExpressions()
            .stream().map(ExpressionWithContext::expressionClassName).toArray(String[]::new);
        if (ArrayUtils.isNotEmpty(expressionClassNames)) {
            classDefBuilder.addAnnotation(
                AnnotationDef.builder(BuildTimeInit.class)
                    .addMember("value", expressionClassNames)
                    .build()
            );
        }
    }
}
