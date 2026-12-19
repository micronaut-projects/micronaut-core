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
package io.micronaut.validation.visitor.retry;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.Set;

/**
 * A {@link TypeElementVisitor} that refuses a method with a {@code @TimeLimit} that can only answer on the
 * thread it is called on: one that returns nothing or a primitive, and does not suspend. A time limit does
 * not interrupt a thread, so every call of such a method would fail. Whether another type is a reactive one is
 * known to the application only, so a method that returns one is checked when it is called.
 *
 * <p>The methods checked are those that are annotated themselves, directly or with an annotation that is
 * annotated. Which methods the annotation of a class applies to is for the bean processor to say, which
 * leaves out the methods a bean is injected or told of its life cycle with: those are checked when called.</p>
 *
 * @author Graeme Rocher
 * @since 5.3.0
 */
@Internal
public final class TimeLimitTypeElementVisitor implements TypeElementVisitor<Object, Object> {

    private static final String ANN = "io.micronaut.retry.annotation.TimeLimit";

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(ANN);
    }

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    @Override
    public TypeElementQuery query() {
        return TypeElementQuery.onlyMethods();
    }

    @Override
    public void visitMethod(MethodElement element, VisitorContext context) {
        if (element.hasDeclaredStereotype(ANN) && !element.isSuspend()) {
            ClassElement returnType = element.getReturnType();
            if (returnType.isVoid() || returnType.isPrimitive() && !returnType.isArray()) {
                context.fail("A method with a @TimeLimit returns a CompletionStage or a reactive type, or is a function that suspends:"
                    + " the method answers on the thread it is called on, which a time limit does not interrupt", element);
            }
        }
    }
}
