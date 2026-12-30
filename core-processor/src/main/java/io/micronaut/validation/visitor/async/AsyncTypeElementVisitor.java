/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.validation.visitor.async;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.utils.DeclaredAsyncTypes;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import org.reactivestreams.Publisher;

import java.util.Set;
import java.util.concurrent.CompletionStage;

/**
 * A {@link TypeElementVisitor} that validates methods annotated with {@code @˚Async} return void or futures.
 *
 * @author graemerocher
 * @since 1.0
 */
@Internal
public final class AsyncTypeElementVisitor implements TypeElementVisitor<Object, Object> {

    private static final String ANN = "io.micronaut.scheduling.annotation.Async";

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
        if (element.hasDeclaredAnnotation(ANN)) {
            ClassElement returnType = element.getReturnType();
            boolean isValid = returnType != null &&
                (returnType.isAssignable(CompletionStage.class) || returnType.isAssignable(void.class) ||
                    returnType.isAssignable(Publisher.class) ||
                    Publishers.getKnownReactiveTypes().stream().anyMatch(returnType::isAssignable) ||
                    DeclaredAsyncTypes.contains(returnType));

            if (!isValid) {
                context.fail("Method must return void, a Reactive Streams type or a subtype of CompletionStage", element);
            }
        }
    }
}
