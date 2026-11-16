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
package io.micronaut.typescript.processing;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;

import java.util.ArrayList;
import java.util.List;

/**
 * Picks the methods of a Java type that TypeScript does not call as they are: the build writes the call of each into
 * the type it generates, and the run time answers through it.
 */
@Internal
final class JavaObjectMethods {

    private static final String BLOCKING = "io.micronaut.core.annotation.Blocking";
    private static final String SINGLE_RESULT = "io.micronaut.core.async.annotation.SingleResult";
    private static final String PUBLISHER = "org.reactivestreams.Publisher";

    private JavaObjectMethods() {
    }

    /**
     * @param type A Java type
     * @return Its methods that block: annotated so, or declared by a type that is. A TypeScript class awaits them,
     *     and the run time calls them off the event loop.
     */
    static List<MethodElement> blocking(ClassElement type) {
        if (isNoJavaObject(type)) {
            return List.of();
        }
        boolean blockingType = type.hasStereotype(BLOCKING);
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method.isPublic() && (blockingType || method.hasStereotype(BLOCKING) || method.getDeclaringType().hasStereotype(BLOCKING))
                && !overridesPlainMethod(method)) {
                methods.add(method);
            }
        }
        return methods;
    }

    /**
     * @param type A Java type
     * @return Its methods that return a publisher and are marked as giving one result. The type of the publisher
     *     does not say so, as that of a {@code Mono} does, so TypeScript is told: it awaits what they return.
     */
    static List<MethodElement> single(ClassElement type) {
        if (isNoJavaObject(type)) {
            return List.of();
        }
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method.isPublic() && method.hasStereotype(SINGLE_RESULT) && method.booleanValue(SINGLE_RESULT).orElse(true)
                && method.getReturnType().getName().equals(PUBLISHER)) {
                methods.add(method);
            }
        }
        return methods;
    }

    private static boolean isNoJavaObject(ClassElement type) {
        return type instanceof TypeScriptClassElement || type instanceof GenericPlaceholderElement || type.isPrimitive() || type.isArray();
    }

    // A method that overrides one that does not block is declared to TypeScript with the return type it overrides, so
    // it is called as it is
    private static boolean overridesPlainMethod(MethodElement method) {
        for (MethodElement overridden : method.getOverriddenMethods()) {
            if (!overridden.hasStereotype(BLOCKING) && !overridden.getDeclaringType().hasStereotype(BLOCKING)) {
                return true;
            }
        }
        return false;
    }
}
