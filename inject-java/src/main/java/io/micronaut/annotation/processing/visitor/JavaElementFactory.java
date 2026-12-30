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
package io.micronaut.annotation.processing.visitor;

import io.micronaut.annotation.processing.PostponeToNextRoundException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementFactory;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.beans.BeanElementBuilder;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.JavaFileObject;
import java.util.Map;
import java.util.Objects;

/**
 * An implementation of {@link ElementFactory} for Java.
 *
 * @author graemerocher
 * @since 2.3.0
 */
@Internal
public class JavaElementFactory implements ElementFactory<Element, TypeElement, ExecutableElement, VariableElement> {

    private final JavaVisitorContext visitorContext;

    public JavaElementFactory(JavaVisitorContext visitorContext) {
        this.visitorContext = Objects.requireNonNull(visitorContext, "Visitor context cannot be null");
    }

    @Override
    public JavaClassElement newClassElement(TypeElement type,
                                            ElementAnnotationMetadataFactory annotationMetadataFactory) {
        ElementKind kind = type.getKind();
        return switch (kind) {
            case ENUM -> new JavaEnumElement(
                new JavaNativeElement.Class(type),
                annotationMetadataFactory,
                visitorContext,
                null
            );
            case ANNOTATION_TYPE -> new JavaAnnotationElement(
                new JavaNativeElement.Class(type),
                annotationMetadataFactory,
                visitorContext
            );
            default -> new JavaClassElement(
                new JavaNativeElement.Class(type),
                annotationMetadataFactory,
                visitorContext
            );
        };
    }

    @Override
    public ClassElement newClassElement(TypeElement type,
                                        ElementAnnotationMetadataFactory annotationMetadataFactory,
                                        Map<String, ClassElement> resolvedGenerics) {
        if (resolvedGenerics.isEmpty()) {
            return newClassElement(type, annotationMetadataFactory);
        }
        return newClassElement(type, annotationMetadataFactory).withTypeArguments(resolvedGenerics);
    }

    @Override
    public JavaClassElement newSourceClassElement(TypeElement type, ElementAnnotationMetadataFactory annotationMetadataFactory) {
        ElementKind kind = type.getKind();
        if (kind == ElementKind.ENUM) {
            return new JavaEnumElement(
                new JavaNativeElement.Class(type),
                annotationMetadataFactory,
                visitorContext,
                null
            ) {
                @Override
                public BeanElementBuilder addAssociatedBean(ClassElement type) {
                    return new JavaBeanDefinitionBuilder(
                        this,
                        type,
                        annotationMetadataFactory,
                        visitorContext
                    );
                }
            };
        } else {
            return new JavaClassElement(
                new JavaNativeElement.Class(type),
                annotationMetadataFactory,
                visitorContext
            ) {
                @Override
                public BeanElementBuilder addAssociatedBean(ClassElement type) {
                    return new JavaBeanDefinitionBuilder(
                        this,
                        type,
                        annotationMetadataFactory,
                        visitorContext
                    );
                }
            };
        }
    }

    @Override
    public JavaMethodElement newSourceMethodElement(ClassElement declaringClass,
                                                    ExecutableElement method,
                                                    ElementAnnotationMetadataFactory annotationMetadataFactory) {
        validateOwningClass(declaringClass);
        failIfPostponeIsNeeded(declaringClass, method);
        return new JavaMethodElement(
            (JavaClassElement) declaringClass,
            new JavaNativeElement.Method(method),
            annotationMetadataFactory,
            visitorContext
        ) {
            @Override
            public BeanElementBuilder addAssociatedBean(ClassElement type) {
                return new JavaBeanDefinitionBuilder(
                    this,
                    type,
                    annotationMetadataFactory,
                    visitorContext
                );
            }
        };
    }

    @Override
    public JavaMethodElement newMethodElement(ClassElement owningType,
                                              ExecutableElement method,
                                              ElementAnnotationMetadataFactory annotationMetadataFactory) {
        validateOwningClass(owningType);
        failIfPostponeIsNeeded(owningType, method);
        return new JavaMethodElement(
            (JavaClassElement) owningType,
            new JavaNativeElement.Method(method),
            annotationMetadataFactory,
            visitorContext
        );
    }

    @Override
    public JavaConstructorElement newConstructorElement(ClassElement owningType,
                                                        ExecutableElement constructor,
                                                        ElementAnnotationMetadataFactory annotationMetadataFactory) {
        validateOwningClass(owningType);
        failIfPostponeIsNeeded(owningType, constructor);
        return new JavaConstructorElement(
            (JavaClassElement) owningType,
            new JavaNativeElement.Method(constructor),
            annotationMetadataFactory,
            visitorContext
        );
    }

    @Override
    public JavaEnumConstantElement newEnumConstantElement(ClassElement owningType,
                                                          VariableElement enumConstant,
                                                          ElementAnnotationMetadataFactory annotationMetadataFactory) {
        if (!(owningType instanceof JavaEnumElement)) {
            throw new IllegalArgumentException("Declaring class must be a JavaEnumElement");
        }
        failIfPostponeIsNeeded(owningType, enumConstant);
        return new JavaEnumConstantElement(
            (JavaEnumElement) owningType,
            new JavaNativeElement.Variable(enumConstant),
            annotationMetadataFactory,
            visitorContext
        );
    }

    @Override
    public JavaFieldElement newFieldElement(ClassElement owningType,
                                            VariableElement field,
                                            ElementAnnotationMetadataFactory annotationMetadataFactory) {
        failIfPostponeIsNeeded(owningType, field);
        return new JavaFieldElement(
            (JavaClassElement) owningType,
            new JavaNativeElement.Variable(field),
            annotationMetadataFactory,
            visitorContext
        );
    }

    private void failIfPostponeIsNeeded(TypedElement member, ExecutableElement executableElement) {
        if (hasUnresolvedType(executableElement) && !isClassFile(executableElement)) {
            throw new PostponeToNextRoundException(member, member.getName() + " " + executableElement);
        }
    }

    private static boolean hasUnresolvedType(ExecutableElement executableElement) {
        if (executableElement.getReturnType().getKind() == TypeKind.ERROR) {
            return true;
        }
        for (VariableElement parameter : executableElement.getParameters()) {
            if (parameter.asType().getKind() == TypeKind.ERROR) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the element is read from a class file. A type that is missing there, such as an optional dependency of a
     * library, is not going to be generated in a later round. Resolving the type still fails.
     */
    private boolean isClassFile(ExecutableElement executableElement) {
        try {
            JavaFileObject file = visitorContext.getElements().getFileObjectOf(executableElement);
            return file != null && file.getKind() == JavaFileObject.Kind.CLASS;
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    private void failIfPostponeIsNeeded(TypedElement member, VariableElement variableElement) {
        TypeMirror type = variableElement.asType();
        if (type.getKind() == TypeKind.ERROR) {
            throw new PostponeToNextRoundException(member, member.getName() + " " + variableElement);
        }
    }

    private static void validateOwningClass(ClassElement owningClass) {
        if (!(owningClass instanceof JavaClassElement)) {
            throw new IllegalArgumentException("Declaring class must be a JavaClassElement");
        }
    }
}
