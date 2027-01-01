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
package io.micronaut.inject.processing;

import io.micronaut.context.annotation.ConfigurationBuilder;
import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.context.annotation.EachProperty;
import io.micronaut.context.annotation.Executable;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Value;
import io.micronaut.context.beans.definition.BeanDefinitionInjectionPoint;
import io.micronaut.context.beans.definition.BeanDefinitionInjectionPoint.PropertyInjectionPoint;
import io.micronaut.context.beans.definition.MethodDefinition;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.processing.definition.ElementBeanDefinitionBuilder;
import io.micronaut.inject.processing.definition.ElementBeanDefinitionBuilderFactory;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.configuration.ConfigurationMetadataBuilder;
import io.micronaut.inject.configuration.builder.ConfigurationBuilderDefinition;
import io.micronaut.inject.configuration.builder.ConfigurationBuilderOfFieldDefinition;
import io.micronaut.inject.configuration.builder.ConfigurationBuilderOfPropertyDefinition;
import io.micronaut.inject.configuration.builder.ConfigurationBuilderPropertyDefinition;
import io.micronaut.inject.utils.BeanInjectionUtils;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Configuration reader bean builder.
 *
 * @param <R> The builder result type
 * @author Denis Stepanov
 * @since 4.0.0
 */
@Internal
final class ConfigurationReaderBeanElementCreator<R> extends DeclaredBeanElementCreator<R> {

    private static final String ANN_REFRESHABLE = "io.micronaut.runtime.context.scope.Refreshable";

    /**
     * Whether a setter, a field, a method or a builder binds configuration after the bean is constructed.
     */
    private boolean boundAfterConstruction;

    ConfigurationReaderBeanElementCreator(ClassElement classElement, VisitorContext visitorContext, ElementBeanDefinitionBuilderFactory<R> beanDefinitionBuilder) {
        super(classElement, visitorContext, false, beanDefinitionBuilder);
    }

    public static boolean isConfigurationProperties(ClassElement classElement) {
        return classElement.hasStereotype(ConfigurationReader.class);
    }

    /**
     * Warns about {@code @Refreshable} on a configuration bean that a refresh does not update in place.
     *
     * @param classElement   The configuration class or interface
     * @param visitorContext The visitor context
     */
    static void warnIfRefreshable(ClassElement classElement, VisitorContext visitorContext) {
        if (isRefreshableConfiguration(classElement)) {
            visitorContext.warn("@Refreshable has no benefit on the configuration bean [" + classElement.getName()
                + "], and can leave the beans that received it with the old values after a refresh. Configuration beans take part in a refresh without it. Remove @Refreshable.", classElement);
        }
    }

    private static boolean isRefreshableConfiguration(ClassElement classElement) {
        // other configuration readers, such as an @Endpoint, are not injected as configuration
        return classElement.hasStereotype(ANN_REFRESHABLE)
            && (classElement.hasStereotype(ConfigurationProperties.class) || classElement.hasStereotype(EachProperty.class));
    }

    @Override
    protected void build(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder) {
        super.build(beanDefinitionBuilder);
        if (boundAfterConstruction && !classElement.isAbstract() && !isBoundThroughConstructor() && isRefreshableConfiguration(classElement)) {
            throw new ProcessingException(classElement, "@Refreshable cannot be used on the mutable configuration class [" + classElement.getName()
                + "], because it stops a refresh from updating the instances that are already injected. Configuration beans take part in a refresh without it. Remove @Refreshable.");
        }
        warnIfRefreshable(classElement, visitorContext);
    }

    /**
     * @return Whether a refresh creates the bean again, rather than updating it in place
     */
    private boolean isBoundThroughConstructor() {
        return classElement.isRecord() || BeanInjectionUtils.findBeanConstructor(classElement)
            .filter(constructor -> constructor.hasAnnotation(ConfigurationInject.class))
            .isPresent();
    }

    private static boolean bindsConfiguration(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.hasStereotype(Property.class) || annotationMetadata.hasStereotype(Value.class);
    }

    @Override
    protected void visitMethodInjectionPoint(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, MethodElement methodElement) {
        // the parameters that a @ConfigurationInject method binds were annotated with their property by the configuration visitor
        boundAfterConstruction |= Arrays.stream(methodElement.getParameters()).anyMatch(ConfigurationReaderBeanElementCreator::bindsConfiguration);
        super.visitMethodInjectionPoint(beanDefinitionBuilder, methodElement);
    }

    @Override
    protected void makeInterceptedForValidationIfNeeded(MethodElement element) {
        // Configuration beans are validated by the introspection
    }

    @Override
    protected boolean processAsProperties() {
        return true;
    }

    @Override
    protected boolean visitProperty(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, PropertyElement propertyElement) {
        Optional<MethodElement> readMethod = propertyElement.getReadMethod();
        Optional<FieldElement> field = propertyElement.getField();
        if (propertyElement.hasStereotype(ConfigurationBuilder.class)) {
            // Exclude / ignore shouldn't affect builders
            if (readMethod.isPresent()) {
                addConfigBuilder(
                    beanDefinitionBuilder,
                    ConfigurationBuilderDefinition.of(classElement, propertyElement, visitorContext)
                );
                return true;
            }
            if (field.isPresent()) {
                FieldElement fieldElement = field.get();
                if (fieldElement.isAccessible(classElement)) {
                    addConfigBuilder(
                        beanDefinitionBuilder,
                        ConfigurationBuilderDefinition.of(classElement, propertyElement, visitorContext)
                    );
                    return true;
                }
                throw new ProcessingException(fieldElement, "ConfigurationBuilder applied to a non accessible (private or package-private/protected in a different package) field must have a corresponding non-private getter method.");
            }
        } else if (!propertyElement.isExcluded()) {
            boolean claimed = visitPropertyValue(beanDefinitionBuilder, classElement, visitorContext, propertyElement);
            boundAfterConstruction |= claimed;
            if (readMethod.isPresent()) {
                MethodElement methodElement = readMethod.get();
                if (methodElement.hasStereotype(Executable.class)) {
                    claimed |= visitExecutableMethod(beanDefinitionBuilder, methodElement);
                }
            }
            return claimed;
        }
        return false;
    }

    @Override
    protected boolean visitField(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, FieldElement fieldElement) {
        if (fieldElement.hasStereotype(ConfigurationBuilder.class)) {
            if (fieldElement.isAccessible(classElement)) {
                addConfigBuilder(
                    beanDefinitionBuilder,
                    ConfigurationBuilderDefinition.of(classElement, fieldElement, visitorContext)
                );
                return true;
            }
            throw new ProcessingException(fieldElement, "ConfigurationBuilder applied to a non accessible (private or package-private/protected in a different package) field must have a corresponding non-private getter method.");
        }
        boolean claimed = super.visitField(beanDefinitionBuilder, fieldElement);
        boundAfterConstruction |= claimed && bindsConfiguration(fieldElement);
        return claimed;
    }

    static <R> boolean visitPropertyValue(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder,
                                          ClassElement classElement,
                                          VisitorContext visitorContext,
                                          PropertyElement propertyElement) {
        Optional<MethodElement> writeMethod = propertyElement.getWriteMethod();
        if (propertyElement.getWriteAccessKind() == PropertyElement.AccessKind.METHOD && writeMethod.isPresent()) {
            MethodElement methodElement = writeMethod.get();
            ParameterElement[] parameters = methodElement.getParameters();
            if (parameters.length != 1) {
                throw new IllegalStateException("Setter method [" + methodElement.getName() + "] must have exactly one parameter");
            }
            ParameterElement parameter = parameters[0];
            AnnotationMetadata annotationMetadata = new AnnotationMetadataHierarchy(propertyElement, parameter).merge();
            annotationMetadata = calculatePath(propertyElement, methodElement, annotationMetadata, visitorContext);
            AnnotationMetadata finalAnnotationMetadata = annotationMetadata;
            methodElement = methodElement
                .withAnnotationMetadata(annotationMetadata)
                .withParameters(Arrays.stream(parameters)
                    .map(p -> p == parameter ? parameter.withAnnotationMetadata(finalAnnotationMetadata) : p)
                    .toArray(ParameterElement[]::new));
            boolean reflectionRequired = methodElement.isReflectionRequired(classElement);
            BeanDefinitionInjectionPoint<ClassElement> injectionPoint = BeanInjectionUtils.createValueInjectionPoint(
                methodElement.getOwningType(), parameter.getGenericType(), annotationMetadata, reflectionRequired, parameter.getName(), visitorContext);
            try {
                beanDefinitionBuilder.addMethodInjection(new MethodDefinition<>(methodElement, annotationMetadata, List.of(injectionPoint), reflectionRequired, true, true, null));
            } catch (IllegalArgumentException e) {
                throw new ProcessingException(methodElement, e.getMessage(), e);
            }
            return true;
        }
        Optional<FieldElement> field = propertyElement.getField();
        if (propertyElement.getWriteAccessKind() == PropertyElement.AccessKind.FIELD && field.isPresent()) {
            FieldElement fieldElement = field.get();
            AnnotationMetadata annotationMetadata = MutableAnnotationMetadata.of(propertyElement.getAnnotationMetadata());
            annotationMetadata = calculatePath(propertyElement, fieldElement, annotationMetadata, visitorContext);
            fieldElement = fieldElement.withAnnotationMetadata(annotationMetadata);
            beanDefinitionBuilder.addFieldPropertyInjection(fieldElement, annotationMetadata, fieldElement.isReflectionRequired(classElement), true, visitorContext);
            return true;
        }
        return false;
    }

    private static AnnotationMetadata calculatePath(PropertyElement propertyElement,
                                                    MemberElement writeMember,
                                                    AnnotationMetadata annotationMetadata,
                                                    VisitorContext visitorContext) {
        String path = ConfigurationMetadataBuilder.calculatePath(
            writeMember.getOwningType(),
            writeMember.getDeclaringType(),
            propertyElement.getGenericType(),
            propertyElement.getName()
        );
        return visitorContext.getAnnotationMetadataBuilder().annotate(annotationMetadata, AnnotationValue.builder(Property.class).member("name", path).build());
    }

    @Override
    protected boolean isInjectPointMethod(MemberElement memberElement) {
        return super.isInjectPointMethod(memberElement) || memberElement.hasDeclaredStereotype(ConfigurationInject.class);
    }

    private void addConfigBuilder(ElementBeanDefinitionBuilder<R> beanDefinitionBuilder, ConfigurationBuilderDefinition builderDefinition) {
        boundAfterConstruction |= !builderDefinition.elements().isEmpty();
        switch (builderDefinition) {
            case ConfigurationBuilderOfFieldDefinition conf -> {
                beanDefinitionBuilder.addFieldConfigurationBuilder(
                    conf.fieldElement(),
                    conf.fieldElement(),
                    convertBuilderMethods(conf.elements())
                );
            }
            case ConfigurationBuilderOfPropertyDefinition conf -> {
                PropertyElement property = conf.property();
                Optional<? extends MemberElement> readMember = property.getReadMember();
                if (readMember.isPresent()) {
                    MemberElement memberElement = readMember.get();
                    if (memberElement instanceof MethodElement method) {
                        beanDefinitionBuilder.addMethodConfigurationBuilder(
                            method,
                            property,
                            convertBuilderMethods(conf.elements())
                        );
                    }
                    if (memberElement instanceof FieldElement field) {
                        beanDefinitionBuilder.addFieldConfigurationBuilder(
                            field,
                            property,
                            convertBuilderMethods(conf.elements())
                        );
                    }
                }
            }
        }
    }

    private List<MethodDefinition<ClassElement, MethodElement>> convertBuilderMethods(List<ConfigurationBuilderPropertyDefinition> elements) {
        return elements.stream().map(e -> {
            MethodElement method = e.method();
            try {
                List<BeanDefinitionInjectionPoint<ClassElement>> injectionPoints = new ArrayList<>();
                BeanDefinitionInjectionPoint.PropertyInjectionPoint<ClassElement> booleanInjectionPoint = null;
                if (method.getParameters().length == 0) {
                    booleanInjectionPoint = new PropertyInjectionPoint<>(e.type(), e.method(), e.name(), e.path());
                } else {
                    injectionPoints.add(new PropertyInjectionPoint<>(e.type(), method.getParameters()[0], e.name(), e.path()));
                }
                return new MethodDefinition<>(method, method, injectionPoints, false, false, false, booleanInjectionPoint);
            } catch (IllegalArgumentException ex) {
                throw new ProcessingException(method, ex.getMessage(), ex);
            }
        }).toList();
    }

}
