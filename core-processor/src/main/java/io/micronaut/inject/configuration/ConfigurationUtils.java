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
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.value.PropertyCatalog;
import io.micronaut.inject.ast.ClassElement;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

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
    /**
     * The calculated prefix before it was hyphenated, only set if it is different.
     */
    private static final String DECLARED_PREFIX = "declaredPrefix";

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
        boolean raw = usesRawCatalog(classElement);
        if (raw) {
            // Calculate these now, so that the result doesn't depend on which type is visited first
            ClassElement type = classElement;
            while (type.isInner() && type.getEnclosingType().isPresent()) {
                type = type.getEnclosingType().get();
                getTypePath(type);
            }
        }
        // Also kept for the normalized catalog, because a configuration nested in this one can use the raw catalog
        String declaredPath = calculatePath(classElement, true);
        // Hyphenate the complete path, as the property keys are: hyphenating the segments one by one can give another result.
        // The entries of the raw catalog keep the names of the keys, so the declared prefix has to be kept to find them.
        String finalPath = raw ? declaredPath : hyphenate(calculatePath(classElement, false));
        classElement.annotate(ConfigurationReader.class, builder -> {
            builder.member(ConfigurationReader.PREFIX, finalPath)
                   .member(ConfigurationReader.PREFIX_CALCULATED, true);
            if (!finalPath.equals(declaredPath)) {
                builder.member(DECLARED_PREFIX, declaredPath);
            }
        });
        return Optional.of(finalPath);
    }

    private static String calculatePath(ClassElement classElement, boolean raw) {
        String path = getPath(classElement);
        if (!redeclaresSuperclassIterablePrefix(classElement, path, raw)) {
            path = prependSuperclasses(classElement, path, raw);
        }
        return prependInners(classElement, path, raw);
    }

    /**
     * Whether the type, or a configuration it is nested in or extends, iterates the raw property catalog.
     */
    private static boolean usesRawCatalog(ClassElement classElement) {
        if (classElement.stringValue(EachProperty.class, "catalog").filter(PropertyCatalog.RAW.name()::equals).isPresent()) {
            return true;
        }
        return classElement.getSuperType().filter(ConfigurationUtils::usesRawCatalog).isPresent()
            || classElement.getInterfaces().stream().anyMatch(ConfigurationUtils::usesRawCatalog)
            || classElement.isInner() && classElement.getEnclosingType().filter(ConfigurationUtils::usesRawCatalog).isPresent();
    }

    /**
     * The prefix that was calculated for a configuration that another one is nested in or extends.
     *
     * @param parent The type with the calculated prefix
     * @param raw    Whether the other configuration uses the raw catalog, whose entries are found by the declared names
     */
    private static String getCalculatedPrefix(ClassElement parent, boolean raw) {
        String prefix = parent.stringValue(ConfigurationReader.class, ConfigurationReader.PREFIX).orElse(StringUtils.EMPTY_STRING);
        // The path of a configuration nested in an iterable one has to start with the path of the latter at runtime
        if (raw && prefix.indexOf('*') == -1) {
            return parent.stringValue(ConfigurationReader.class, DECLARED_PREFIX).orElse(prefix);
        }
        return prefix;
    }

    /**
     * Whether the type declares {@link EachProperty} with the iterable prefix of the configuration
     * superclass it extends, e.g. a subclass that replaces an {@link EachProperty} configuration:
     * the prefix is then the same as the superclass one rather than nested in it.
     */
    private static boolean redeclaresSuperclassIterablePrefix(ClassElement classElement, String path, boolean raw) {
        if (classElement.isInterface() || !classElement.hasDeclaredAnnotation(EachProperty.class)) {
            return false;
        }
        Optional<ClassElement> superType = classElement.getSuperType();
        while (superType.isPresent() && !superType.get().hasStereotype(ConfigurationReader.class)) {
            superType = superType.get().getSuperType();
        }
        if (superType.isEmpty() || !superType.get().hasDeclaredAnnotation(EachProperty.class)) {
            return false;
        }
        String superPath = getRequiredTypePath(superType.get());
        if (raw) {
            // Different spellings are different keys in the raw catalog
            return superType.get().stringValue(ConfigurationReader.class, DECLARED_PREFIX).orElse(superPath).equals(path);
        }
        return superPath.equals(hyphenate(path));
    }

    /**
     * Hyphenates a path except for the segments with placeholders, which are resolved later with the name as it is written.
     */
    private static String hyphenate(String path) {
        if (!path.contains("${")) {
            return NameUtils.hyphenate(path);
        }
        List<String> segments = splitPath(path);
        // Hyphenate the complete path, because the result for a segment can depend on the segments before it
        String[] hyphenated = NameUtils.hyphenate(segments.stream()
            .map(segment -> segment.contains("${") ? "placeholder" : segment)
            .collect(Collectors.joining("."))).split("\\.", -1);
        for (int i = 0; i < hyphenated.length; i++) {
            if (segments.get(i).contains("${")) {
                hyphenated[i] = segments.get(i);
            }
        }
        return String.join(".", hyphenated);
    }

    /**
     * Splits a path at its dots, except for those within a placeholder, which can belong to a default value.
     */
    private static List<String> splitPath(String path) {
        List<String> segments = new ArrayList<>();
        int start = 0;
        int depth = 0;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (path.startsWith("${", i)) {
                depth++;
            } else if (c == '}' && depth > 0) {
                depth--;
            } else if (c == '.' && depth == 0) {
                segments.add(path.substring(start, i));
                start = i + 1;
            }
        }
        segments.add(path.substring(start));
        return segments;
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

    private static String prependInners(ClassElement classElement, String path, boolean raw) {
        Optional<ClassElement> inner = classElement.getEnclosingType();
        while (classElement.isInner() && inner.isPresent()) {
            ClassElement enclosingType = inner.get();
            if (enclosingType.isTrue(ConfigurationReader.class, ConfigurationReader.PREFIX_CALCULATED)) {
                path = combinePaths(getCalculatedPrefix(enclosingType, raw), path);
                break;
            } else {
                String parentPrefix = getPath(enclosingType);
                path = combinePaths(parentPrefix, path);
                if (!redeclaresSuperclassIterablePrefix(enclosingType, parentPrefix, raw)) {
                    path = prependSuperclasses(enclosingType, path, raw);
                }
            }
            inner = enclosingType.getEnclosingType();
        }
        return path;
    }

    private static String prependSuperclasses(ClassElement declaringType, String path, boolean raw) {
        if (declaringType.isInterface()) {
            path = prependInterfaces(declaringType, path, raw);
        } else {
            Optional<ClassElement> optionalSuperType = declaringType.getSuperType();
            while (optionalSuperType.isPresent()) {
                ClassElement superType = optionalSuperType.get();
                if (superType.isTrue(ConfigurationReader.class, ConfigurationReader.PREFIX_CALCULATED)) {
                    path = combinePaths(getCalculatedPrefix(superType, raw), path);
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

    private static String prependInterfaces(ClassElement declaringType, String path, boolean raw) {
        ClassElement superInterface = resolveSuperInterface(declaringType);
        while (superInterface != null) {
            if (superInterface.isTrue(ConfigurationReader.class, ConfigurationReader.PREFIX_CALCULATED)) {
                return combinePaths(getCalculatedPrefix(superInterface, raw), path);
            }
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
