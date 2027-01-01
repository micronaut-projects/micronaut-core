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
package io.micronaut.context.visitor;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.BeanProperties;
import io.micronaut.context.annotation.ConfigurationBuilder;
import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.context.annotation.EachProperty;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.type.DefaultArgument;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.PropertyElementQuery;
import io.micronaut.inject.configuration.ConfigurationMetadata;
import io.micronaut.inject.configuration.ConfigurationMetadataBuilder;
import io.micronaut.inject.configuration.ConfigurationMetadataWriter;
import io.micronaut.inject.configuration.ConfigurationUtils;
import io.micronaut.inject.configuration.PropertyMetadata;
import io.micronaut.inject.configuration.builder.ConfigurationBuilderDefinition;
import io.micronaut.inject.configuration.builder.ConfigurationBuilderPropertyDefinition;
import io.micronaut.inject.validation.RequiresValidation;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;

/**
 * The visitor adds Validated annotation if one of the parameters is a constraint or @Valid.
 *
 * @author Denis Stepanov
 * @since 3.7.0
 */
@Internal
public class ConfigurationMetadataWriterVisitor implements TypeElementVisitor<ConfigurationReader, Object> {
  private static final List<String> CONSTRUCTOR_PARAMETERS_INJECTION_ANN =
        Arrays.asList(Property.class.getName(), Value.class.getName(), Parameter.class.getName(), AnnotationUtil.QUALIFIER, AnnotationUtil.INJECT);

    private static final String ANN_CONFIGURATION_ADVICE = "io.micronaut.runtime.context.env.ConfigurationAdvice";

    private ConfigurationMetadataBuilder metadataBuilder = new ConfigurationMetadataBuilder();

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.AGGREGATING;
    }

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(ConfigurationProperties.class.getName(), EachProperty.class.getName(), ConfigurationReader.class.getName(), "io.micronaut.management.endpoint.annotation.Endpoint");
    }

    @Override
    public void finish(VisitorContext visitorContext) {
        if (metadataBuilder.hasMetadata()) {
            ServiceLoader<ConfigurationMetadataWriter> writers = ServiceLoader.load(ConfigurationMetadataWriter.class, getClass().getClassLoader());
            try {
                for (ConfigurationMetadataWriter writer : writers) {
                    try {
                        writer.write(metadataBuilder, visitorContext);
                    } catch (IOException e) {
                        visitorContext.warn("Error occurred writing configuration metadata: " + e.getMessage(), null);
                    }
                }
            } catch (ServiceConfigurationError e) {
                visitorContext.warn("Unable to load ConfigurationMetadataWriter due to : " + e.getMessage(), null);
            }
        }
        metadataBuilder = new ConfigurationMetadataBuilder();
    }

    @Override
    public TypeElementQuery query() {
        return TypeElementQuery.onlyClass();
    }

    @Override
    public void visitClass(ClassElement classElement, VisitorContext context) {

        if (!classElement.hasStereotype(ConfigurationReader.class)) {
            return;
        }

        ConfigurationMetadata configurationMetadata = metadataBuilder.visitProperties(classElement);
        String prefix = configurationMetadata.getName();
        classElement.annotate(ConfigurationReader.class, builder -> builder.member(ConfigurationReader.PREFIX, prefix));

        boolean anInterface = classElement.isInterface();
        if (anInterface) {
            classElement.annotate(ANN_CONFIGURATION_ADVICE);
        }
        if (classElement.hasStereotype(RequiresValidation.class)) {
            classElement.annotate(Introspected.class);
        }

        classElement.getPrimaryConstructor()
            .ifPresent(constructorElement -> applyConfigurationInjectionIfNecessary(classElement, constructorElement, context));

        Set<MemberElement> processed = new HashSet<>();

        classElement.getBeanProperties(PropertyElementQuery.of(classElement)
                .visibility(BeanProperties.Visibility.ANY))
            .forEach(propertyElement -> {
                if (propertyElement.hasStereotype(ConfigurationBuilder.class)) {
                    Optional<MethodElement> readMethod = propertyElement.getReadMethod();
                    Optional<FieldElement> field = propertyElement.getField();
                    // Exclude / ignore shouldn't affect builders
                    if (readMethod.isPresent()) {
                        visitConfigurationBuilder(
                            prefix,
                            ConfigurationBuilderDefinition.of(classElement, propertyElement, context)
                        );
                    } else if (field.isPresent()) {
                        FieldElement fieldElement = field.get();
                        if (fieldElement.isAccessible(classElement)) {
                            visitConfigurationBuilder(
                                prefix,
                                ConfigurationBuilderDefinition.of(classElement, propertyElement, context)
                            );
                        }
                        processed.add(fieldElement);
                    }
                } else if (!propertyElement.isExcluded()) {
                    if (notProcessed(propertyElement.getName(), propertyElement.getDeclaringType())) {
                        if (anInterface) {
                            Optional<? extends MethodElement> readMethod = propertyElement.getReadMethod();
                            if (readMethod.isPresent()) {
                                MethodElement methodElement = readMethod.get();
                                // We should skip these getters as valid read methods
                                if (!methodElement.getReturnType().isVoid() && !methodElement.hasParameters()) {
                                    abstractGetMethod(methodElement, propertyElement, context);
                                    processed.add(methodElement);
                                }
                            }
                        } else {
                            Optional<? extends MemberElement> writeMemberElement = propertyElement.getWriteMember();
                            if (writeMemberElement.isPresent() && !propertyElement.getType().hasStereotype(ConfigurationProperties.class)) {
                                MemberElement memberElement = writeMemberElement.get();
                                PropertyMetadata metadata = visitProperty(
                                    memberElement.getOwningType(),
                                    memberElement.getDeclaringType(),
                                    propertyElement.getGenericType(),
                                    propertyElement.getName(),
                                    ConfigurationUtils.getBoundName(propertyElement),
                                    getPropertyDocs(propertyElement),
                                    propertyElement.getAnnotationMetadata().stringValue(Bindable.class, "defaultValue").orElse(null)
                                );
                                if (memberElement instanceof MethodElement methodElement) {
                                    annotateProperty(methodElement, metadata.getPath());
                                }
                                processed.add(memberElement);
                                propertyElement.getField().ifPresent(processed::add);
                            }
                        }
                    }
                }
            });

        classElement.getMethods().forEach(methodElement -> {
            if (!methodElement.isStatic() && isInjectPointMethod(methodElement)) {
                applyConfigurationInjectionIfNecessary(classElement, methodElement, context);
            } else if (anInterface && !processed.contains(methodElement)) {
                if (methodElement.isDefault()) {
                    context.warn("Default methods are skipped on @ConfigurationProperties interfaces: " + methodElement, methodElement);
                    return;
                }
                if (methodElement.hasParameters()) {
                    context.fail("Only getter methods are allowed on @ConfigurationProperties interfaces: " + methodElement + ". You can change the accessors using @AccessorsStyle annotation", methodElement.getOwningType());
                    return;
                }
                if (methodElement.getReturnType().isVoid()) {
                    context.fail("Getter methods must return a value @ConfigurationProperties interfaces: " + methodElement, methodElement);
                    return;
                }
                context.fail("Method format unrecognized for @ConfigurationProperties interfaces: " + methodElement, methodElement);
            }
        });
        classElement.getFields().forEach(fieldElement -> {
            if (!fieldElement.isStatic()
                && fieldElement.isAccessible(classElement)
                && !processed.contains(fieldElement)
                && fieldElement.hasStereotype(ConfigurationBuilder.class)) {
                visitConfigurationBuilder(
                    prefix,
                    ConfigurationBuilderDefinition.of(classElement, fieldElement, context)
                );
            }
        });
    }

    @Nullable
    private String getPropertyDocs(PropertyElement propertyElement) {
        String doc = propertyElement.getDocumentation(true).orElse(null);
        Optional<MethodElement> writeMethod = propertyElement.getWriteMethod();
        if (writeMethod.isPresent()) {
            Optional<String> documentation = writeMethod.get().getDocumentation(true);
            if (documentation.isPresent()) {
                doc = documentation.get();
            }
        }
        return doc;
    }

    private void annotateProperty(Element memberElement, String path) {
        memberElement.annotate(Property.class, (builder) -> builder.member("name", path));
    }

    private void annotateProperty(MethodElement methodElement, String path) {
        methodElement.getMethodAnnotationMetadata().annotate(Property.class, (builder) -> builder.member("name", path));
    }

    private boolean notProcessed(String prop, ClassElement declaringType) {
        return metadataBuilder.findProperty(declaringType.getName(), prop) == null;
    }

    /**
     * Visits a property. The metadata keeps the name of the property in the class, which finds the property again,
     * and only the path has the name that the property is bound to. Properties of a class that are bound to the same
     * key share one entry.
     */
    private PropertyMetadata visitProperty(ClassElement owningType,
                                           ClassElement declaringType,
                                           ClassElement propertyType,
                                           String name,
                                           String boundName,
                                           @Nullable String description,
                                           @Nullable String defaultValue) {
        String path = ConfigurationMetadataBuilder.calculatePath(owningType, declaringType, propertyType, boundName);
        PropertyMetadata visited = metadataBuilder.findPropertyByPath(owningType.getName(), path);
        if (visited != null) {
            visited.addOtherName(name);
            return visited;
        }
        return metadataBuilder.visitProperty(
            owningType,
            declaringType,
            propertyType,
            name,
            path,
            description,
            defaultValue
        );
    }

    private void visitConfigurationBuilder(String prefix, ConfigurationBuilderDefinition builderDefinition) {
        String configurationPrefix = metadataBuilder.visitBuilder(prefix, builderDefinition.builderElement(), builderDefinition.builderType()).getName();
        if (!configurationPrefix.isEmpty()) {
            configurationPrefix += ".";
        }

        for (ConfigurationBuilderPropertyDefinition methodDefinition : builderDefinition.elements()) {
            MethodElement method = methodDefinition.method();
            PropertyMetadata metadata = metadataBuilder.visitProperty(
                method.getOwningType(),
                method.getDeclaringType(),
                methodDefinition.type(),
                configurationPrefix + methodDefinition.name(),
                methodDefinition.path(),
                null,
                null
            );
            // the JSON schema reads the type arguments of the method's parameter, such as the value type of a map
            // the member the builder is read from: the read method of a property if it has one, else its field
            MemberElement builderElement = builderDefinition.builderElement();
            MemberElement readMember = builderElement;
            if (builderElement instanceof PropertyElement property) {
                Optional<MethodElement> readMethod = property.getReadMethod();
                Optional<FieldElement> field = property.getField();
                if (readMethod.isPresent()) {
                    readMember = readMethod.get();
                } else if (field.isPresent()) {
                    readMember = field.get();
                }
            }
            metadata.setBuilderMethod(
                builderElement.getOwningType().getName(),
                readMember.getName(),
                readMember instanceof MethodElement,
                method.getName()
            );
        }
    }

    private boolean isInjectPointMethod(MemberElement memberElement) {
        return memberElement.hasDeclaredStereotype(AnnotationUtil.INJECT) || memberElement.hasDeclaredStereotype(ConfigurationInject.class);
    }

    private void applyConfigurationInjectionIfNecessary(ClassElement classElement,
                                                        MethodElement constructor,
                                                        VisitorContext visitorContext) {
        if (!classElement.isRecord() && !constructor.hasAnnotation(ConfigurationInject.class)) {
            return;
        }
        if (classElement.isRecord()) {
            final List<PropertyElement> beanProperties = constructor
                .getDeclaringType()
                .getBeanProperties();
            final ParameterElement[] parameters = constructor.getParameters();
            if (beanProperties.size() == parameters.length) {
                // Record component names are unique and a record cannot inherit properties,
                // so there is exactly one bean property per constructor parameter name.
                final Map<String, PropertyElement> propertiesByName = CollectionUtils.newHashMap(beanProperties.size());
                for (PropertyElement beanProperty : beanProperties) {
                    propertiesByName.put(beanProperty.getName(), beanProperty);
                }
                for (ParameterElement parameter : parameters) {
                    final PropertyElement bp = propertiesByName.get(parameter.getName());
                    if (bp == null || CONSTRUCTOR_PARAMETERS_INJECTION_ANN.stream().noneMatch(bp::hasStereotype)) {
                        if (bp != null) {
                            inheritBoundName(parameter, bp);
                        }
                        processConfigurationInjectParameter(constructor.getDeclaringType(), parameter, visitorContext);
                    }
                }
                return;
            }
        }
        processConfigurationInject(constructor, visitorContext);
    }

    /**
     * An explicit canonical constructor doesn't get the annotations of the record components.
     */
    private void inheritBoundName(ParameterElement parameter, PropertyElement component) {
        String name = parameter.getName();
        String boundName = ConfigurationUtils.getBoundName(component, name);
        if (!boundName.equals(name) && ConfigurationUtils.getBoundName(parameter, name).equals(name)) {
            parameter.annotate(Bindable.class, builder -> builder.value(boundName));
        }
    }

    private void processConfigurationInject(MethodElement injectMethod, VisitorContext visitorContext) {
        for (ParameterElement parameter : injectMethod.getParameters()) {
            if (CONSTRUCTOR_PARAMETERS_INJECTION_ANN.stream().noneMatch(parameter::hasStereotype)) {
                processConfigurationInjectParameter(injectMethod.getDeclaringType(), parameter, visitorContext);
            }
        }
    }

    private void processConfigurationInjectParameter(ClassElement declaringType,
                                                     ParameterElement parameter,
                                                     VisitorContext visitorContext) {
        if (ConfigurationReaderVisitor.isPropertyParameter(parameter, visitorContext)) {
            String boundName = ConfigurationUtils.getBoundName(parameter, parameter.getName());
            String path = ConfigurationMetadataBuilder.calculatePath(
                parameter.getMethodElement().getOwningType(),
                parameter.getMethodElement().getDeclaringType(),
                parameter.getGenericType(),
                boundName
            );
            PropertyMetadata pm = metadataBuilder.findProperty(declaringType.getName(), parameter.getName());
            // Parameters of different methods can have the same name and be bound to different keys
            if (pm == null || !path.equals(pm.getPath())) {
                pm = visitProperty(
                    parameter.getMethodElement().getOwningType(),
                    parameter.getMethodElement().getDeclaringType(),
                    parameter.getGenericType(),
                    parameter.getName(),
                    boundName,
                    parameter.getDocumentation(true).orElse(null),
                    parameter.stringValue(Bindable.class, "defaultValue").orElse(null)
                );
            }
            annotateProperty(parameter, pm.getPath());
        }
    }

    public static boolean isPropertyParameter(ParameterElement parameter, VisitorContext visitorContext) {
        ClassElement genericType = parameter.getGenericType();
        return isPropertyParameter(genericType, visitorContext);
    }

    private static boolean isPropertyParameter(ClassElement genericType, VisitorContext visitorContext) {
        if (genericType.isOptional() || genericType.isContainerType() || isProvider(genericType)) {
            ClassElement finalParameterType = genericType;
            genericType = genericType.getOptionalValueType().or(finalParameterType::getFirstTypeArgument).orElse(genericType);
            // Get the class with type annotations
            genericType = visitorContext.getClassElement(genericType.getCanonicalName()).orElse(genericType);
        } else if (genericType.isAssignable(Map.class)) {
            ClassElement t = genericType.getTypeArguments().get("V");
            if (t != null) {
                genericType = t;
            }
        }
        return !genericType.hasStereotype(AnnotationUtil.SCOPE) && !genericType.hasStereotype(Bean.class);
    }

    private static boolean isProvider(ClassElement genericType) {
        String name = genericType.getName();
        for (String type : DefaultArgument.PROVIDER_TYPES) {
            if (name.equals(type)) {
                return true;
            }
        }
        return false;
    }

    private void abstractGetMethod(MethodElement method, PropertyElement propertyElement, VisitorContext context) {

        boolean isPropertyParameter = isPropertyParameter(method.getGenericReturnType(), context);
        final String propertyName = propertyElement.getName();
        if (isPropertyParameter) {
            PropertyMetadata pm = metadataBuilder.findProperty(method.getOwningType().getName(), propertyName);
            if (pm == null) {
                pm = visitProperty(
                    method.getOwningType(),
                    method.getOwningType(), // interface methods don't inherit the prefix
                    method.getReturnType(),
                    propertyName,
                    ConfigurationUtils.getBoundName(method, propertyName),
                    method.getDocumentation(true).orElse(method.getReturnType().getDocumentation(true).orElse(null)),
                    method.getAnnotationMetadata().stringValue(Bindable.class, "defaultValue").orElse(null)
                );
            }
            annotateProperty(method, pm.getPath());
        }

        method.annotate(ANN_CONFIGURATION_ADVICE, annBuilder -> {

            if (!isPropertyParameter) {
                annBuilder.member("bean", true);
            }
            if (method.hasStereotype(EachProperty.class)) {
                annBuilder.member("iterable", true);
            }
        });
    }
}
