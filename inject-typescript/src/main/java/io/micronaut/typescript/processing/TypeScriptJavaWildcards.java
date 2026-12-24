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
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.polyglot.processing.JavaTypeNames;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.typescript.processing.TypeScriptClassElement.JavaMethod;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Writes the parameters of a Java method that a class implements where they have a wildcard bounded by a type variable of
 * the Java type, as in {@code Argument<? extends T>}. A method overrides that one only with the wildcard, which there is
 * no element for once the variable stands for a TypeScript class, so it is read from the declaration of the method.
 */
@Internal
final class TypeScriptJavaWildcards {

    private TypeScriptJavaWildcards() {
    }

    /**
     * @param method A Java method, as the class has it
     * @param index The index of a parameter
     * @return The type of the parameter
     */
    static TypeDef parameter(JavaMethod method, int index) {
        TypeMirror declared = method.erasedParameters().contains(index) ? method.declaredParameter(index) : null;
        TypeDef written = declared == null ? null : type(declared, method.typeArguments());
        return written == null ? JavaSignatures.sourceSignatureType(method.parameter(index)) : written;
    }

    // The type with what the type variables of the class stand for, or null where the class does not say
    private static @Nullable TypeDef type(TypeMirror declared, Map<String, ClassElement> typeArguments) {
        if (declared instanceof PrimitiveType primitive) {
            return TypeDef.primitive(primitive.getKind().name().toLowerCase(Locale.ROOT));
        }
        if (declared instanceof ArrayType array) {
            TypeDef component = type(array.getComponentType(), typeArguments);
            return component == null ? null : TypeDef.array(component);
        }
        if (declared instanceof WildcardType wildcard) {
            TypeMirror bound = wildcard.getSuperBound() != null ? wildcard.getSuperBound() : wildcard.getExtendsBound();
            if (bound == null) {
                return TypeDef.wildcard();
            }
            TypeDef written = type(bound, typeArguments);
            if (written == null) {
                return null;
            }
            return wildcard.getSuperBound() != null ? TypeDef.wildcardSupertypeOf(written) : TypeDef.wildcardSubtypeOf(written);
        }
        if (declared instanceof TypeVariable variable) {
            String name = variable.asElement().getSimpleName().toString();
            if (!(variable.asElement().getEnclosingElement() instanceof TypeElement)) {
                // by its name: the bound of a wildcard is rendered without the method in scope
                return ClassTypeDef.of(name);
            }
            ClassElement argument = typeArguments.get(name);
            return argument == null ? null : JavaSignatures.sourceSignatureType(argument, true, Map.of());
        }
        if (!(declared instanceof DeclaredType type) || !(type.asElement() instanceof TypeElement element)) {
            return null;
        }
        List<TypeDef> arguments = new ArrayList<>();
        for (TypeMirror argument : type.getTypeArguments()) {
            TypeDef written = type(argument, typeArguments);
            if (written == null) {
                return null;
            }
            arguments.add(written);
        }
        ClassTypeDef raw = JavaTypeNames.of(binaryName(element));
        return arguments.isEmpty() ? raw : TypeDef.parameterized(raw, arguments);
    }

    private static String binaryName(TypeElement type) {
        Element enclosing = type.getEnclosingElement();
        return enclosing instanceof TypeElement outer ? binaryName(outer) + '$' + type.getSimpleName() : type.getQualifiedName().toString();
    }
}
