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

import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.context.annotation.EachProperty;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;

/**
 * An util class to calculate configuration paths.
 *
 * @author Denis Stepanov
 * @since 4.0.0
 */
@Internal
public final class ConfigurationUtils {

    private static final String EACH_PROPERTY_LIST_SUFFIX = "[*]";
    private static final String EACH_PROPERTY_MAP_SUFFIX = ".*";

    private ConfigurationUtils() {
    }

    public static String buildPropertyPath(ClassElement owningType, ClassElement declaringType, String propertyName) {
        String typePath;
        if (declaringType.hasStereotype(ConfigurationReader.class)) {
            typePath = getRequiredTypePath(declaringType);
        } else {
            typePath = getRequiredTypePath(owningType);
        }
        return typePath + '.' + propertyName;
    }

    /**
     * The name a property has in the configuration: the {@link Bindable#value()} if there is one, otherwise the given name.
     *
     * @param annotationMetadata The annotations of the member or parameter the property is bound to
     * @param name               The name to use when the annotations don't give one
     * @return The name of the property in the configuration
     * @since 5.4.0
     */
    public static String getBoundName(AnnotationMetadata annotationMetadata, String name) {
        return annotationMetadata.stringValue(Bindable.class).filter(StringUtils::isNotEmpty).orElse(name);
    }

    /**
     * The name a property that is written through a setter or a field has in the configuration. The
     * {@link Bindable#value()} can be on the parameter of the setter, or on any member of the property.
     *
     * @param propertyElement The property
     * @return The name of the property in the configuration
     * @since 5.4.0
     */
    public static String getBoundName(PropertyElement propertyElement) {
        String name = getBoundName(propertyElement, propertyElement.getName());
        Optional<MethodElement> writeMethod = propertyElement.getWriteMethod();
        if (propertyElement.getWriteAccessKind() == PropertyElement.AccessKind.METHOD && writeMethod.isPresent()) {
            ParameterElement[] parameters = writeMethod.get().getParameters();
            if (parameters.length == 1) {
                return getBoundName(parameters[0], name);
            }
        }
        return name;
    }

    public static String getRequiredTypePath(ClassElement classElement) {
        return getTypePath(classElement).orElseThrow(() -> new IllegalStateException("Prefix is required for " + classElement));
    }

    public static Optional<String> getTypePath(ClassElement classElement) {
        if (!classElement.hasStereotype(ConfigurationReader.class)) {
            return Optional.of(StringUtils.EMPTY_STRING);
        }
        if (classElement.isTrue(ConfigurationReader.class, ConfigurationReader.PREFIX_CALCULATED)) {
            return classElement.stringValue(ConfigurationReader.class, ConfigurationReader.PREFIX);
        }
        String path = getPath(classElement);
        if (!redeclaresSuperclassIterablePrefix(classElement, path)) {
            path = prependSuperclasses(classElement, path);
        }
        path = prependInners(classElement, path);
        String finalPath = path;
        classElement.annotate(ConfigurationReader.class, builder ->
            builder.member(ConfigurationReader.PREFIX, finalPath)
                   .member(ConfigurationReader.PREFIX_CALCULATED, true)
        );
        return Optional.of(path);
    }

    /**
     * Whether the type declares {@link EachProperty} with the iterable prefix of the configuration
     * superclass it extends, e.g. a subclass that replaces an {@link EachProperty} configuration:
     * the prefix is then the same as the superclass one rather than nested in it.
     */
    private static boolean redeclaresSuperclassIterablePrefix(ClassElement classElement, String path) {
        if (classElement.isInterface() || !classElement.hasDeclaredAnnotation(EachProperty.class)) {
            return false;
        }
        Optional<ClassElement> superType = classElement.getSuperType();
        while (superType.isPresent() && !superType.get().hasStereotype(ConfigurationReader.class)) {
            superType = superType.get().getSuperType();
        }
        return superType.isPresent()
            && superType.get().hasDeclaredAnnotation(EachProperty.class)
            && getTypePath(superType.get()).map(path::equals).orElse(false);
    }

    private static String combinePaths(String p1, String p2) {
        if (StringUtils.isNotEmpty(p1) && StringUtils.isNotEmpty(p2)) {
            return p1 + '.' + p2;
        }
        if (StringUtils.isNotEmpty(p1)) {
            return p1;
        }
        return p2;
    }

    private static String getPath(AnnotationMetadata annotationMetadata) {
        Optional<String> basePrefixOptional = annotationMetadata.stringValue(ConfigurationReader.class, ConfigurationReader.BASE_PREFIX);
        Optional<String> prefixOptional = annotationMetadata.stringValue(ConfigurationReader.class, ConfigurationReader.PREFIX);
        String prefix;
        if (basePrefixOptional.isPresent()) {
            if (prefixOptional.isEmpty()) {
                prefix = basePrefixOptional.get();
            } else {
                prefix = prefixOptional.map(p -> basePrefixOptional.get() + '.' + p).orElse(null);
            }
        } else {
            prefix = prefixOptional.orElse(null);
        }
        if (annotationMetadata.hasDeclaredAnnotation(EachProperty.class)) {
            return computeIterablePrefix(annotationMetadata, prefix);
        }
        if (prefix == null) {
            return StringUtils.EMPTY_STRING;
        }
        return prefix;
    }

    private static String computeIterablePrefix(AnnotationMetadata annotationMetadata, @Nullable String prefix) {
        if (prefix == null) {
            prefix = StringUtils.EMPTY_STRING;
        }
        Objects.requireNonNull(prefix);
        if (annotationMetadata.booleanValue(EachProperty.class, "list").orElse(false)) {
            if (!prefix.endsWith(EACH_PROPERTY_LIST_SUFFIX)) {
                return prefix + EACH_PROPERTY_LIST_SUFFIX;
            } else {
                return prefix;
            }
        } else {
            if (!prefix.endsWith(EACH_PROPERTY_MAP_SUFFIX)) {
                return prefix + EACH_PROPERTY_MAP_SUFFIX;
            } else {
                return prefix;
            }
        }
    }

    private static String prependInners(ClassElement classElement, String path) {
        Optional<ClassElement> inner = classElement.getEnclosingType();
        while (classElement.isInner() && inner.isPresent()) {
            ClassElement enclosingType = inner.get();
            if (enclosingType.isTrue(ConfigurationReader.class, ConfigurationReader.PREFIX_CALCULATED)) {
                String parentPrefix = enclosingType.stringValue(ConfigurationReader.class, ConfigurationReader.PREFIX)
                        .orElse(StringUtils.EMPTY_STRING);
                path = combinePaths(parentPrefix, path);
                break;
            } else {
                String parentPrefix = getPath(enclosingType);
                path = combinePaths(parentPrefix, path);
                if (!redeclaresSuperclassIterablePrefix(enclosingType, parentPrefix)) {
                    path = prependSuperclasses(enclosingType, path);
                }
            }
            inner = enclosingType.getEnclosingType();
        }
        return path;
    }

    private static String prependSuperclasses(ClassElement declaringType, String path) {
        if (declaringType.isInterface()) {
            path = prependInterfaces(declaringType, path);
        } else {
            Optional<ClassElement> optionalSuperType = declaringType.getSuperType();
            while (optionalSuperType.isPresent()) {
                ClassElement superType = optionalSuperType.get();
                if (superType.isTrue(ConfigurationReader.class, ConfigurationReader.PREFIX_CALCULATED)) {
                    String parentPrefix = superType.stringValue(ConfigurationReader.class, ConfigurationReader.PREFIX)
                            .orElse(StringUtils.EMPTY_STRING);
                    path = combinePaths(parentPrefix, path);
                    break;
                } else {
                    String parentConfig = getPath(superType);
                    if (StringUtils.isNotEmpty(parentConfig)) {
                        path = combinePaths(parentConfig, path);
                    }
                    optionalSuperType = superType.getSuperType();
                }
            }
        }
        return path;
    }

    private static String prependInterfaces(ClassElement declaringType, String path) {
        ClassElement superInterface = resolveSuperInterface(declaringType);
        while (superInterface != null) {
            String parentConfig = getPath(superInterface);
            if (StringUtils.isNotEmpty(parentConfig)) {
                path = combinePaths(parentConfig, path);
            }
            superInterface = resolveSuperInterface(superInterface);
        }
        return path;
    }

    @Nullable
    private static ClassElement resolveSuperInterface(ClassElement declaringType) {
        return declaringType.getInterfaces().stream()
                .filter(tm -> tm.hasStereotype(ConfigurationReader.class))
                .findFirst()
                .orElse(null);
    }

}
