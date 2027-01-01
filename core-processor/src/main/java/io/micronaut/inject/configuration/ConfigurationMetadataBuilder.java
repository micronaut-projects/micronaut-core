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
package io.micronaut.inject.configuration;

import io.micronaut.context.annotation.BeanProperties;
import io.micronaut.context.annotation.ConfigurationBuilder;
import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.writer.OriginatingElements;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.micronaut.inject.configuration.ConfigurationUtils.buildPropertyPath;
import static io.micronaut.inject.configuration.ConfigurationUtils.getRequiredTypePath;

/**
 * <p>A builder for producing metadata for the available {@link io.micronaut.context.annotation.ConfigurationProperties}.</p>
 *
 * <p>This data can then be subsequently written to a format readable by IDEs
 * (like spring-configuration-metadata.json for example).</p>
 *
 * @author Graeme Rocher
 * @author Denis Stepanov
 * @since 1.0
 */
@NullUnmarked
public class ConfigurationMetadataBuilder {

    /**
     * @deprecated Should not be used with the static state
     */
    @SuppressWarnings({"StaticVariableName", "VisibilityModifier"})
    @Deprecated(forRemoval = true, since = "4.10")
    public static final ConfigurationMetadataBuilder INSTANCE = new ConfigurationMetadataBuilder();

    /**
     * Orders properties by their path so that the generated metadata does not depend on the order in which
     * the compiler happens to visit the configuration classes.
     */
    private static final Comparator<PropertyMetadata> PROPERTY_ORDER = Comparator
        .comparing(PropertyMetadata::getPath, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(PropertyMetadata::getDeclaringType, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(PropertyMetadata::getName, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(PropertyMetadata::getType, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(PropertyMetadata::getDescription, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(PropertyMetadata::getDefaultValue, Comparator.nullsFirst(Comparator.naturalOrder()));

    /**
     * Orders configurations by their name (prefix) so that the generated metadata does not depend on the order in which
     * the compiler happens to visit the configuration classes.
     */
    private static final Comparator<ConfigurationMetadata> CONFIGURATION_ORDER = Comparator
        .comparing(ConfigurationMetadata::getName, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(ConfigurationMetadata::getType, Comparator.nullsFirst(Comparator.naturalOrder()))
        .thenComparing(ConfigurationMetadata::getDescription, Comparator.nullsFirst(Comparator.naturalOrder()));

    private final OriginatingElements originatingElements = OriginatingElements.of();
    private final List<PropertyMetadata> properties = new ArrayList<>();
    private final Map<String, PropertyMetadata> propertyIndex = new HashMap<>();
    private final Map<String, PropertyMetadata> propertyPathIndex = new HashMap<>();
    private final List<ConfigurationMetadata> configurations = new ArrayList<>();

    /**
     * @return The originating elements for the builder.
     */
    public Element[] getOriginatingElements() {
        return originatingElements.getOriginatingElements();
    }

    /**
     * The visited properties, sorted by path (then declaring type, name, type, description and default value) so that
     * the output is reproducible regardless of the order in which the classes were visited.
     *
     * @return The properties
     */
    public List<PropertyMetadata> getProperties() {
        List<PropertyMetadata> sorted = new ArrayList<>(properties);
        sorted.sort(PROPERTY_ORDER);
        return Collections.unmodifiableList(sorted);
    }

    /**
     * Finds a property already visited for the given declaring type and name.
     *
     * @param declaringType The declaring type name as recorded on the metadata
     * @param name          The property name
     * @return The property metadata, or {@code null} if none was visited
     * @since 5.2.0
     */
    @Nullable
    public PropertyMetadata findProperty(String declaringType, String name) {
        return propertyIndex.get(propertyKey(declaringType, name));
    }

    /**
     * Finds a property already visited for the given declaring type and path.
     *
     * @param declaringType The declaring type name as recorded on the metadata
     * @param path          The path of the property
     * @return The property metadata, or {@code null} if none was visited
     * @since 5.4.0
     */
    @Nullable
    public PropertyMetadata findPropertyByPath(String declaringType, String path) {
        return propertyPathIndex.get(propertyKey(declaringType, path));
    }

    private static String propertyKey(String declaringType, String name) {
        return declaringType + '#' + name;
    }

    /**
     * The visited configurations, sorted by name (then type and description) so that the output is reproducible
     * regardless of the order in which the classes were visited.
     *
     * @return The configurations
     */
    public List<ConfigurationMetadata> getConfigurations() {
        List<ConfigurationMetadata> sorted = new ArrayList<>(configurations);
        sorted.sort(CONFIGURATION_ORDER);
        return Collections.unmodifiableList(sorted);
    }

    /**
     * @return Whether any metadata is present
     */
    public boolean hasMetadata() {
        return !properties.isEmpty() || !configurations.isEmpty();
    }

    /**
     * Visit a {@link io.micronaut.context.annotation.ConfigurationProperties} class.
     *
     * @param classElement The type of the {@link io.micronaut.context.annotation.ConfigurationProperties}
     * @return This {@link ConfigurationMetadata}
     */
    public ConfigurationMetadata visitProperties(ClassElement classElement) {
        originatingElements.addOriginatingElement(classElement);
        String path = getRequiredTypePath(classElement);
        ConfigurationMetadata configurationMetadata = new ConfigurationMetadata();
        configurationMetadata.name = NameUtils.hyphenate(path, true);
        configurationMetadata.type = classElement.getType().getName();
        configurationMetadata.description = classElement.getDocumentation(true).orElse(null);
        configurationMetadata.includes = CollectionUtils.setOf(classElement.stringValues(ConfigurationReader.class, "includes"));
        configurationMetadata.excludes = CollectionUtils.setOf(classElement.stringValues(ConfigurationReader.class, "excludes"));
        this.configurations.add(configurationMetadata);
        return configurationMetadata;
    }

    /**
     * Visit a {@link io.micronaut.context.annotation.ConfigurationBuilder} build element.
     *
     * @param prefix The prefix
     * @param builderElement The builder element
     * @param builderType The type of the {@link io.micronaut.context.annotation.ConfigurationBuilder}
     * @return This {@link ConfigurationMetadata}
     */
    public ConfigurationMetadata visitBuilder(String prefix, MemberElement builderElement, ClassElement builderType) {
        originatingElements.addOriginatingElement(builderElement);
        String path = builderElement.stringValue(ConfigurationBuilder.class).orElse("");
        if (prefix.isEmpty()) {
            if (!path.isEmpty()) {
                path = prefix;
            }
        } else {
            if (path.isEmpty()) {
                path = prefix;
            } else {
                path = prefix + "." + path;
            }
        }

        ConfigurationMetadata configurationMetadata = new ConfigurationMetadata();
        configurationMetadata.name = NameUtils.hyphenate(path, true);
        configurationMetadata.type = builderType.getName();
        configurationMetadata.description = builderElement.getDocumentation(true).orElse(null);
        configurationMetadata.includes = CollectionUtils.setOf(builderElement.stringValues(BeanProperties.class, BeanProperties.MEMBER_INCLUDES));
        configurationMetadata.excludes = CollectionUtils.setOf(builderElement.stringValues(BeanProperties.class, BeanProperties.MEMBER_EXCLUDES));
        this.configurations.add(configurationMetadata);
        return configurationMetadata;
    }

    /**
     * Visit a configuration property.
     *
     * @param owningType    The type that owns the property
     * @param declaringType The declaring type of the property
     * @param propertyType  The property type
     * @param name          The property name
     * @param description   A description for the property
     * @param defaultValue  The default value of the property (only used for constant values such as strings, numbers,
     *                      enums etc.)
     * @return This property metadata
     */
    public PropertyMetadata visitProperty(ClassElement owningType,
                                          ClassElement declaringType,
                                          ClassElement propertyType,
                                          String name,
                                          @Nullable String description,
                                          @Nullable String defaultValue) {
        String path;
        if (propertyType.hasStereotype(ConfigurationReader.class)) {
            path = ConfigurationUtils.getRequiredTypePath(propertyType);
        } else {
            path = NameUtils.hyphenate(buildPropertyPath(owningType, declaringType, name), true);
        }
        return visitProperty(
            owningType,
            declaringType,
            propertyType,
            name,
            path,
            description,
            defaultValue
        );
    }

    /**
     * Visit a configuration property.
     *
     * @param owningType    The type that owns the property
     * @param declaringType The declaring type of the property
     * @param propertyType  The property type
     * @param name          The property name
     * @param path          The property path
     * @param description   A description for the property
     * @param defaultValue  The default value of the property (only used for constant values such as strings, numbers,
     *                      enums etc.)
     * @return This property metadata
     */
    public PropertyMetadata visitProperty(ClassElement owningType,
                                          ClassElement declaringType,
                                          ClassElement propertyType,
                                          String name,
                                          String path,
                                          @Nullable String description,
                                          @Nullable String defaultValue) {
        originatingElements.addOriginatingElement(owningType);

        PropertyMetadata metadata = new PropertyMetadata();
        metadata.declaringType = owningType.getName();
        metadata.name = name;
        metadata.path = path;
        metadata.type = typeName(propertyType);
        metadata.description = description;
        metadata.defaultValue = defaultValue;
        properties.add(metadata);
        propertyIndex.putIfAbsent(propertyKey(metadata.declaringType, name), metadata);
        propertyPathIndex.putIfAbsent(propertyKey(metadata.declaringType, path), metadata);
        return metadata;
    }

    /**
     * The name of a property type, with a {@code []} for each array dimension: an element names its component
     * type and keeps the dimensions apart, so {@code Map<String, String>[]} would otherwise read as a plain map.
     *
     * @param propertyType The property type
     * @return The type name
     */
    private static String typeName(ClassElement propertyType) {
        String name = propertyType.getType().getName();
        return propertyType.isArray() ? name + "[]".repeat(propertyType.getArrayDimensions()) : name;
    }

    /**
     * Calculate the path.
     *
     * @param owningType    The type that owns the property
     * @param declaringType The declaring type of the property
     * @param propertyType  The property type
     * @param name          The property name
     *                      enums etc.)
     * @return This property metadata
     */
    public static String calculatePath(ClassElement owningType,
                                       ClassElement declaringType,
                                       ClassElement propertyType,
                                       String name) {
        if (propertyType.hasStereotype(ConfigurationReader.class)) {
            return ConfigurationUtils.getRequiredTypePath(propertyType);
        }
        return NameUtils.hyphenate(buildPropertyPath(owningType, declaringType, name), true);
    }

    /**
     * Reset the state.
     */
    @Internal
    public static void reset() {
        INSTANCE.properties.clear();
        INSTANCE.propertyIndex.clear();
        INSTANCE.propertyPathIndex.clear();
        INSTANCE.configurations.clear();
    }
}
