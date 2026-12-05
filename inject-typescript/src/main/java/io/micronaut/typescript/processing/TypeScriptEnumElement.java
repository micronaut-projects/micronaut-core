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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;

import javax.lang.model.element.Element;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.ElementFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * An {@code enum} of a TypeScript source. Its constants say what the members are in JavaScript, a string or a number,
 * as the constant value of each: that is what a member is in JSON, which a visitor that describes the application
 * to its callers has to know.
 */
@Internal
final class TypeScriptEnumElement extends TypeScriptClassElement implements EnumElement {

    private static final String VALUE_METHOD = "jsValue";

    TypeScriptEnumElement(TypeScriptProcessingEnvironment environment, Type type, ElementAnnotationMetadataFactory metadataFactory) {
        super(environment, type, null, 0, metadataFactory);
    }

    @Override
    public List<String> values() {
        return getNativeType().enumConstants();
    }

    @Override
    public List<EnumConstantElement> elements() {
        List<EnumConstantElement> constants = new ArrayList<>();
        for (String constant : getNativeType().enumConstants()) {
            constants.add(new Constant(environment, this, constant));
        }
        return constants;
    }

    // The constants are fields to a query that asks for constants
    @Override
    @SuppressWarnings("unchecked")
    public <T extends io.micronaut.inject.ast.Element> List<T> getEnclosedElements(ElementQuery<T> query) {
        ElementQuery.Result<T> result = query.result();
        Class<T> type = result.getElementType();
        List<T> members = super.getEnclosedElements(query);
        if (type == MethodElement.class && !result.isOnlyAbstract() && !result.isOnlyDeclared()) {
            // The method the Java enum answers the value of a member with, which says what the members are in
            // JSON: text or a number. No member of the TypeScript enum stands for it, and a visitor that describes
            // the application asks the enum for the method that is marked as its value.
            List<T> withValue = new ArrayList<>(members);
            environment.java().getClassElement(getName()).ifPresent(java -> {
                for (T method : java.getEnclosedElements(query)) {
                    if (method.getName().equals(VALUE_METHOD)) {
                        withValue.add(method);
                    }
                }
            });
            members = withValue;
        }
        if (type != EnumConstantElement.class && !(result.isIncludeEnumConstants() && (type == FieldElement.class || type == MemberElement.class))
            || result.isOnlyInstance() || result.isOnlyAbstract()) {
            return members;
        }
        List<T> all = new ArrayList<>();
        for (EnumConstantElement constant : elements()) {
            if (result.getNamePredicates().stream().allMatch(predicate -> predicate.test(constant.getName()))
                && result.getAnnotationPredicates().stream().allMatch(predicate -> predicate.test(constant))
                && result.getModifierPredicates().stream().allMatch(predicate -> predicate.test(constant.getModifiers()))
                && result.getTypePredicates().stream().allMatch(predicate -> predicate.test(this))
                && result.getElementPredicates().stream().allMatch(predicate -> predicate.test((T) constant))) {
                all.add((T) constant);
            }
        }
        all.addAll(members);
        return all;
    }

    @Override
    protected TypeScriptClassElement copyThis() {
        return new TypeScriptEnumElement(environment, getNativeType(), elementAnnotationMetadataFactory);
    }

    /**
     * A member of the enum.
     */
    private static final class Constant extends AbstractTypeScriptElement implements EnumConstantElement {

        private final TypeScriptEnumElement declaring;
        private final String name;

        Constant(TypeScriptProcessingEnvironment environment, TypeScriptEnumElement declaring, String name) {
            super(environment);
            this.declaring = declaring;
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public Object getNativeType() {
            return name;
        }

        @Override
        public ClassElement getType() {
            return declaring;
        }

        @Override
        public ClassElement getDeclaringType() {
            return declaring;
        }

        @Override
        public Object getConstantValue() {
            return TypeScriptEnumStubs.value(declaring.getNativeType(), name);
        }

        @Override
        public boolean isStatic() {
            return true;
        }

        @Override
        public boolean isFinal() {
            return true;
        }

        @Override
        public Optional<String> getDocumentation(boolean parseContent) {
            return documented(environment.documentation(declaring.getName(), name), parseContent);
        }

        @Override
        public Element element() {
            for (VariableElement field : ElementFilter.fieldsIn(declaring.element().getEnclosedElements())) {
                if (field.getSimpleName().contentEquals(name)) {
                    return field;
                }
            }
            throw new IllegalStateException("The Java enum of " + declaring.getName() + " has no constant " + name);
        }

        @Override
        protected Constant copyThis() {
            return new Constant(environment, declaring, name);
        }

        @Override
        public FieldElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
            return (FieldElement) copyWith(annotationMetadata);
        }
    }
}
