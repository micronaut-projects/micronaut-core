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
package io.micronaut.inject.annotation;

import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationDefaultValuesProvider;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.value.OptionalValues;

import java.lang.annotation.Annotation;
import java.lang.reflect.Array;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Default implementation of {@link AnnotationMetadata}.
 *
 * <p>
 * NOTE: Although required to be public This is an internal class and should not be referenced directly in user code
 * </p>
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
public class DefaultAnnotationMetadata extends AbstractAnnotationMetadata implements AnnotationMetadata, Cloneable, EnvironmentAnnotationMetadata {

    /**
     * Resolves the defaults when the annotation value is asked for them, instead of on every lookup.
     */
    private static final AnnotationDefaultValuesProvider DEFAULT_VALUES_PROVIDER = AnnotationMetadataSupport::getDefaultValuesOrNull;

    @Nullable
    Map<String, Map<CharSequence, Object>> declaredAnnotations;
    @Nullable
    Map<String, Map<CharSequence, Object>> allAnnotations;
    @Nullable
    Map<String, Map<CharSequence, Object>> declaredStereotypes;
    @Nullable
    Map<String, Map<CharSequence, Object>> allStereotypes;
    @Nullable
    Map<String, List<String>> annotationsByStereotype;

    /**
     * The shared cache of the metadata that has not cached values by type yet: never written to, and of the same type
     * as the caches so that reading them stays monomorphic.
     */
    private static final ConcurrentHashMap<String, List> NO_CACHED_VALUES = new ConcurrentHashMap<>(1);

    // Created on the first cached lookup: most metadata never resolves values by type. The field is only replaced
    // by a new ConcurrentHashMap, volatile publishes it
    @SuppressWarnings("java:S3077")
    private volatile ConcurrentHashMap<String, List> annotationValuesByType = NO_CACHED_VALUES;
    private volatile int annotationValuesByTypeVersion;

    private final boolean hasPropertyExpressions;
    private final boolean hasEvaluatedExpressions;

    /**
     * Constructs empty annotation metadata.
     */
    @Internal
    protected DefaultAnnotationMetadata() {
        hasPropertyExpressions = false;
        hasEvaluatedExpressions = false;
    }

    /**
     * This constructor is designed to be used by compile time produced subclasses.
     *
     * @param declaredAnnotations     The directly declared annotations
     * @param declaredStereotypes     The directly declared stereotypes
     * @param allStereotypes          All stereotypes
     * @param allAnnotations          All annotations
     * @param annotationsByStereotype The annotations by stereotype
     */
    @Internal
    @UsedByGeneratedCode
    public DefaultAnnotationMetadata(
            @Nullable Map<String, Map<CharSequence, Object>> declaredAnnotations,
            @Nullable Map<String, Map<CharSequence, Object>> declaredStereotypes,
            @Nullable Map<String, Map<CharSequence, Object>> allStereotypes,
            @Nullable Map<String, Map<CharSequence, Object>> allAnnotations,
            @Nullable Map<String, List<String>> annotationsByStereotype) {
        this(declaredAnnotations, declaredStereotypes, allStereotypes, allAnnotations, annotationsByStereotype, true);
    }

    /**
     * This constructor is designed to be used by compile time produced subclasses.
     *
     * @param declaredAnnotations     The directly declared annotations
     * @param declaredStereotypes     The directly declared stereotypes
     * @param allStereotypes          All stereotypes
     * @param allAnnotations          All annotations
     * @param annotationsByStereotype The annotations by stereotype
     * @param hasPropertyExpressions  Whether property expressions exist in the metadata
     */
    @Internal
    @UsedByGeneratedCode
    public DefaultAnnotationMetadata(
            @Nullable Map<String, Map<CharSequence, Object>> declaredAnnotations,
            @Nullable Map<String, Map<CharSequence, Object>> declaredStereotypes,
            @Nullable Map<String, Map<CharSequence, Object>> allStereotypes,
            @Nullable Map<String, Map<CharSequence, Object>> allAnnotations,
            @Nullable Map<String, List<String>> annotationsByStereotype,
            boolean hasPropertyExpressions) {
        this(declaredAnnotations, declaredStereotypes, allStereotypes, allAnnotations, annotationsByStereotype, hasPropertyExpressions, false);
    }

    /**
     * This constructor is designed to be used by compile time produced subclasses.
     *
     * @param declaredAnnotations      The directly declared annotations
     * @param declaredStereotypes      The directly declared stereotypes
     * @param allStereotypes           All stereotypes
     * @param allAnnotations           All annotations
     * @param annotationsByStereotype  The annotations by stereotype
     * @param hasPropertyExpressions   Whether property expressions exist in the metadata
     * @param hasEvaluatedExpressions  Whether evaluated expressions exist in the metadata
     */
    @Internal
    @UsedByGeneratedCode
    public DefaultAnnotationMetadata(
            @Nullable Map<String, Map<CharSequence, Object>> declaredAnnotations,
            @Nullable Map<String, Map<CharSequence, Object>> declaredStereotypes,
            @Nullable Map<String, Map<CharSequence, Object>> allStereotypes,
            @Nullable Map<String, Map<CharSequence, Object>> allAnnotations,
            @Nullable Map<String, List<String>> annotationsByStereotype,
            boolean hasPropertyExpressions,
            boolean hasEvaluatedExpressions) {
        this.declaredAnnotations = declaredAnnotations;
        this.declaredStereotypes = declaredStereotypes;
        this.allStereotypes = allStereotypes;
        this.allAnnotations = allAnnotations;
        this.annotationsByStereotype = annotationsByStereotype;
        this.hasPropertyExpressions = hasPropertyExpressions;
        this.hasEvaluatedExpressions = hasEvaluatedExpressions;
    }

    /**
     * Creates the metadata of an element that declares everything it has: the declared annotations and stereotypes are
     * all of them, and are shared rather than stored twice.
     *
     * @param declaredAnnotations     The declared annotations, which are all the annotations
     * @param declaredStereotypes     The declared stereotypes, which are all the stereotypes
     * @param annotationsByStereotype The annotations by stereotype
     * @param hasPropertyExpressions  Whether property expressions exist in the metadata
     * @param hasEvaluatedExpressions Whether evaluated expressions exist in the metadata
     * @return The metadata
     * @since 5.3.0
     */
    @Internal
    @UsedByGeneratedCode
    public static DefaultAnnotationMetadata ofDeclared(
            @Nullable Map<String, Map<CharSequence, Object>> declaredAnnotations,
            @Nullable Map<String, Map<CharSequence, Object>> declaredStereotypes,
            @Nullable Map<String, List<String>> annotationsByStereotype,
            boolean hasPropertyExpressions,
            boolean hasEvaluatedExpressions) {
        return new DefaultAnnotationMetadata(
            declaredAnnotations,
            declaredStereotypes,
            declaredStereotypes,
            declaredAnnotations,
            annotationsByStereotype,
            hasPropertyExpressions,
            hasEvaluatedExpressions
        );
    }

    @Override
    public AnnotationMetadata getDeclaredMetadata() {
        if (isDeclaredOnly() && stereotypesOnlyListDeclaredAnnotations()) {
            return this;
        }
        return new DefaultAnnotationMetadata(
                this.declaredAnnotations,
                this.declaredStereotypes,
                this.declaredStereotypes,
                this.declaredAnnotations,
                declaredAnnotationsByStereotype(),
                hasPropertyExpressions(),
                hasEvaluatedExpressions()
        );
    }

    /**
     * @return True if this metadata only contains what the element declares
     */
    private boolean isDeclaredOnly() {
        return declaredAnnotations == allAnnotations && declaredStereotypes == allStereotypes;
    }

    /**
     * @return True if every annotation {@link #annotationsByStereotype} lists is declared, so that
     * {@link #declaredAnnotationsByStereotype()} would not narrow it. The compiler removes the annotations that are
     * not retained at runtime, but not their names from the stereotype lists.
     */
    private boolean stereotypesOnlyListDeclaredAnnotations() {
        if (annotationsByStereotype == null) {
            return true;
        }
        for (List<String> annotations : annotationsByStereotype.values()) {
            for (String annotation : annotations) {
                if ((declaredAnnotations == null || !declaredAnnotations.containsKey(annotation))
                        && (declaredStereotypes == null || !declaredStereotypes.containsKey(annotation))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Narrows {@link #annotationsByStereotype} to the annotations that are declared, so that a declared only
     * view doesn't report the stereotypes of the annotations it doesn't contain.
     *
     * @return The annotations by stereotype of the declared annotations
     */
    @Nullable
    Map<String, List<String>> declaredAnnotationsByStereotype() {
        if (annotationsByStereotype == null || annotationsByStereotype.isEmpty()) {
            return annotationsByStereotype;
        }
        Map<String, List<String>> result = new LinkedHashMap<>(annotationsByStereotype.size());
        for (Map.Entry<String, List<String>> e : annotationsByStereotype.entrySet()) {
            List<String> declared = null;
            for (String annotation : e.getValue()) {
                if ((declaredAnnotations != null && declaredAnnotations.containsKey(annotation))
                        || (declaredStereotypes != null && declaredStereotypes.containsKey(annotation))) {
                    if (declared == null) {
                        declared = new ArrayList<>(e.getValue().size());
                    }
                    declared.add(annotation);
                }
            }
            if (declared != null) {
                result.put(e.getKey(), declared);
            }
        }
        return result.isEmpty() ? null : result;
    }

    @Override
    public boolean hasPropertyExpressions() {
        return hasPropertyExpressions;
    }

    @Override
    public boolean hasEvaluatedExpressions() {
        return hasEvaluatedExpressions;
    }

    @Override
    public Map<CharSequence, Object> getDefaultValues(String annotation) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        return AnnotationMetadataSupport.getDefaultValues(annotation);
    }

    @Override
    public boolean isPresent(String annotation, String member) {
        if (allAnnotations == null || StringUtils.isEmpty(annotation)) {
            return false;
        }
        Map<CharSequence, Object> values = allAnnotations.get(annotation);
        if (values != null) {
            return values.containsKey(member);
        }
        if (allStereotypes != null) {
            values = allStereotypes.get(annotation);
            if (values != null) {
                return values.containsKey(member);
            }
        }
        return false;
    }

    @Override
    public <E extends Enum<E>> Optional<E> enumValue(String annotation, Class<E> enumType) {
        return enumValue(annotation, VALUE_MEMBER, enumType, null);
    }

    @Override
    public <E extends Enum<E>> Optional<E> enumValue(String annotation, String member, Class<E> enumType) {
        return enumValue(annotation, member, enumType, null);
    }

    @Override
    public <E extends Enum<E>> Optional<E> enumValue(Class<? extends Annotation> annotation, Class<E> enumType) {
        return enumValue(annotation, VALUE_MEMBER, enumType);
    }

    @Override
    public <E extends Enum<E>> Optional<E> enumValue(Class<? extends Annotation> annotation, String member, Class<E> enumType) {
        return enumValue(annotation, member, enumType, null);
    }

    /**
     * Retrieve the class value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param enumType    The enum type
     * @param valueMapper The value mapper
     * @param <E>         The enum type
     * @return The class value
     */
    @Override
    @Internal
    public <E extends Enum<E>> Optional<E> enumValue(Class<? extends Annotation> annotation, String member, Class<E> enumType, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawSingleValue(repeatableTypeName, VALUE_MEMBER, valueMapper);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return annotationValue.enumValue(member, enumType, valueMapper);
            }
            return Optional.empty();
        } else {
            return enumValue(annotation.getName(), member, enumType, valueMapper);
        }
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(String annotation, Class<E> enumType) {
        return enumValues(annotation, VALUE_MEMBER, enumType, null);
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(String annotation, String member, Class<E> enumType) {
        return enumValues(annotation, member, enumType, null);
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(Class<? extends Annotation> annotation, Class<E> enumType) {
        return enumValues(annotation, VALUE_MEMBER, enumType, null);
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(Class<? extends Annotation> annotation, String member, Class<E> enumType) {
        return enumValues(annotation, member, enumType, null);
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(Class<? extends Annotation> annotation, String member, Class<E> enumType, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("enumType", enumType);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawValue(repeatableTypeName, member);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return annotationValue.enumValues(member, enumType);
            }
            return (E[]) Array.newInstance(enumType, 0);
        } else {
            Object v = getRawValue(annotation.getName(), member);
            return AnnotationValue.resolveEnumValues(enumType, v);
        }
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(String annotation, String member, Class<E> enumType, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("enumType", enumType);
        Object v = getRawValue(annotation, member);
        return AnnotationValue.resolveEnumValues(enumType, v);
    }

    /**
     * Retrieve the class value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param enumType    The enum type
     * @param valueMapper The value mapper
     * @param <E>         The enum type
     * @return The class value
     */
    @Override
    @Internal
    public <E extends Enum<E>> Optional<E> enumValue(String annotation, String member, Class<E> enumType, @Nullable Function<Object, Object> valueMapper) {
        Object rawValue = getRawSingleValue(annotation, member, valueMapper);
        return enumValueOf(enumType, rawValue);
    }

    private <E extends Enum<E>> Optional<E> enumValueOf(Class<E> enumType, @Nullable Object rawValue) {
        if (rawValue != null) {
            if (enumType.isInstance(rawValue)) {
                return Optional.of((E) rawValue);
            } else {
                try {
                    return Optional.of(Enum.valueOf(enumType, rawValue.toString()));
                } catch (Exception e) {
                    return Optional.empty();
                }
            }
        }
        return Optional.empty();
    }

    @Override
    public <T> Class<T>[] classValues(String annotation, String member) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);

        Object rawSingleValue = getRawValue(annotation, member);
        //noinspection unchecked
        Class<T>[] classes = (Class<T>[]) AnnotationValue.resolveClassValues(rawSingleValue);
        if (classes != null) {
            return classes;
        }
        //noinspection unchecked
        return (Class<T>[]) ReflectionUtils.EMPTY_CLASS_ARRAY;
    }

    @Override
    public <T> Class<T>[] classValues(Class<? extends Annotation> annotation, String member) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawSingleValue(repeatableTypeName, member, null);
            if (v instanceof AnnotationValue<?> annotationValue) {
                Class<?>[] classes = annotationValue.classValues(member);
                return (Class<T>[]) classes;
            }
            //noinspection unchecked
            return (Class<T>[]) ReflectionUtils.EMPTY_CLASS_ARRAY;
        } else {
            return classValues(annotation.getName(), member);
        }
    }

    @Override
    public Optional<Class> classValue(Class<? extends Annotation> annotation, String member) {
        return classValue(annotation, member, null);
    }

    /**
     * Retrieve the class value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The class value
     */
    @Override
    public Optional<Class> classValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawSingleValue(repeatableTypeName, member, valueMapper);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return (Optional) (annotationValue.classValue(member, valueMapper));
            }
            return Optional.empty();
        } else {
            return classValue(annotation.getName(), member, valueMapper);
        }
    }

    @Override
    public Optional<Class> classValue(String annotation, String member) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        return classValue(annotation, member, null);
    }

    /**
     * Retrieve the class value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The class value
     */
    @Override
    @Internal
    public Optional<Class> classValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        Object rawValue = getRawSingleValue(annotation, member, valueMapper);
        if (rawValue instanceof AnnotationClassValue annotationClassValue) {
            return annotationClassValue.getType();
        } else if (rawValue instanceof Class class1) {
            return Optional.of(class1);
        } else if (rawValue != null) {
            return ConversionService.SHARED.convert(rawValue, Class.class);
        }
        return Optional.empty();
    }

    @Override
    public OptionalInt intValue(String annotation, String member) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);

        return intValue(annotation, member, null);
    }

    @Override
    public OptionalInt intValue(Class<? extends Annotation> annotation, String member) {
        return intValue(annotation, member, null);
    }

    /**
     * Retrieve the int value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The int value
     */
    @Override
    @Internal
    public OptionalInt intValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawSingleValue(repeatableTypeName, VALUE_MEMBER, valueMapper);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return annotationValue.intValue(member, valueMapper);
            }
            return OptionalInt.empty();
        } else {
            return intValue(annotation.getName(), member, valueMapper);
        }
    }

    @Override
    public Optional<Boolean> booleanValue(String annotation, String member) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);

        return booleanValue(annotation, member, null);
    }

    @Override
    public Optional<Boolean> booleanValue(Class<? extends Annotation> annotation, String member) {
        return booleanValue(annotation, member, null);
    }

    /**
     * Retrieve the boolean value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The boolean value
     */
    @Override
    public Optional<Boolean> booleanValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawSingleValue(repeatableTypeName, VALUE_MEMBER, null);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return annotationValue.booleanValue(member, valueMapper);
            }
            return Optional.empty();
        } else {
            return booleanValue(annotation.getName(), member, valueMapper);
        }
    }

    /**
     * Retrieve the boolean value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The boolean value
     */
    @Override
    public Optional<Boolean> booleanValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        Object rawValue = getRawSingleValue(annotation, member, valueMapper);
        if (rawValue instanceof Boolean aBoolean) {
            return Optional.of(aBoolean);
        } else if (rawValue != null) {
            return Optional.of(StringUtils.isTrue(rawValue.toString()));
        }
        return Optional.empty();
    }

    @Override
    public OptionalLong longValue(String annotation, String member) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);

        return longValue(annotation, member, null);
    }

    @Override
    public OptionalLong longValue(Class<? extends Annotation> annotation, String member) {
        return longValue(annotation, member, null);
    }

    /**
     * Retrieve the long value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The long value
     */
    @Override
    @Internal
    public OptionalLong longValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawSingleValue(repeatableTypeName, VALUE_MEMBER, valueMapper);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return annotationValue.longValue(member, valueMapper);
            }
            return OptionalLong.empty();
        } else {
            return longValue(annotation.getName(), member, valueMapper);
        }
    }

    /**
     * Retrieve the long value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The long value
     */
    @Override
    public OptionalLong longValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        Object rawValue = getRawSingleValue(annotation, member, valueMapper);
        if (rawValue instanceof Number number) {
            return OptionalLong.of(number.longValue());
        } else if (rawValue instanceof CharSequence) {
            final String str = rawValue.toString();
            if (StringUtils.isNotEmpty(str)) {
                try {
                    final long i = Long.parseLong(str);
                    return OptionalLong.of(i);
                } catch (NumberFormatException e) {
                    throw new ConfigurationException("Invalid value [" + str + "] of [" + member + "] of annotation [" + annotation + "]: " + e.getMessage(), e);
                }
            }

        }
        return OptionalLong.empty();
    }

    /**
     * Retrieve the int value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The int value
     */
    @Override
    public OptionalInt intValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        Object rawValue = getRawSingleValue(annotation, member, valueMapper);
        if (rawValue instanceof Number number) {
            return OptionalInt.of(number.intValue());
        } else if (rawValue instanceof CharSequence) {
            final String str = rawValue.toString();
            if (StringUtils.isNotEmpty(str)) {
                try {
                    final int i = Integer.parseInt(str);
                    return OptionalInt.of(i);
                } catch (NumberFormatException e) {
                    throw new ConfigurationException("Invalid value [" + str + "] of [" + member + "] of annotation [" + annotation + "]: " + e.getMessage(), e);
                }
            }

        }
        return OptionalInt.empty();
    }

    @Override
    public Optional<String> stringValue(Class<? extends Annotation> annotation, String member) {
        return stringValue(annotation, member, null);
    }

    /**
     * Retrieve the string value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The int value
     */
    @Override
    public Optional<String> stringValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawSingleValue(repeatableTypeName, VALUE_MEMBER, valueMapper);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return annotationValue.stringValue(member, valueMapper);
            }
            return Optional.empty();
        } else {
            return stringValue(annotation.getName(), member, valueMapper);
        }
    }

    @Override
    public String[] stringValues(Class<? extends Annotation> annotation, String member) {
        return stringValues(annotation.getName(), member, null);
    }

    @Override
    public String[] stringValues(String annotation, String member) {
        return stringValues(annotation, member, null);
    }

    /**
     * Retrieve the string value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The int value
     */
    @Override
    public String[] stringValues(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawValue(repeatableTypeName, member);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return annotationValue.stringValues(member, valueMapper);
            }
            return StringUtils.EMPTY_STRING_ARRAY;
        } else {
            Object v = getRawValue(annotation.getName(), member);
            String[] strings = AnnotationValue.resolveStringValues(v, valueMapper);
            return strings != null ? strings : StringUtils.EMPTY_STRING_ARRAY;
        }
    }

    /**
     * Retrieve the string value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The int value
     */
    @Override
    public String [] stringValues(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        Object v = getRawValue(annotation, member);
        String[] strings = AnnotationValue.resolveStringValues(v, valueMapper);
        return strings != null ? strings : StringUtils.EMPTY_STRING_ARRAY;
    }

    @Override
    public Optional<String> stringValue(String annotation, String member) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        return stringValue(annotation, member, null);
    }

    /**
     * Retrieve the string value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The string value
     */
    @Override
    public Optional<String> stringValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        Object rawValue = getRawSingleValue(annotation, member, valueMapper);
        if (rawValue instanceof String s) {
            // Performance optimization to check for the actual class first to avoid the type-check polution
            return Optional.of(s);
        } else if (rawValue instanceof CharSequence) {
            return Optional.of(rawValue.toString());
        } else if (rawValue instanceof Class<?> aClass) {
            String name = aClass.getName();
            return Optional.of(name);
        } else if (rawValue != null) {
            return Optional.of(rawValue.toString());
        }
        return Optional.empty();
    }

    @Override
    public boolean isTrue(Class<? extends Annotation> annotation, String member) {
        return isTrue(annotation, member, null);
    }

    /**
     * Retrieve the boolean value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The boolean value
     */
    @Override
    public boolean isTrue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawSingleValue(repeatableTypeName, VALUE_MEMBER, valueMapper);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return annotationValue.isTrue(member, valueMapper);
            }
            return false;
        } else {
            return isTrue(annotation.getName(), member, valueMapper);
        }
    }

    @Override
    public boolean isTrue(String annotation, String member) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);

        return isTrue(annotation, member, null);
    }

    /**
     * Retrieve the boolean value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The boolean value
     */
    @Override
    public boolean isTrue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        Object rawValue = getRawSingleValue(annotation, member, valueMapper);
        if (rawValue instanceof Boolean aBoolean) {
            return aBoolean;
        } else if (rawValue != null) {
            String booleanString = rawValue.toString().toLowerCase(Locale.ENGLISH);
            return StringUtils.isTrue(booleanString);
        }
        return false;
    }

    @Override
    public boolean isFalse(String annotation, String member) {
        return !isTrue(annotation, member);
    }

    @Override
    public OptionalDouble doubleValue(String annotation, String member) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        return doubleValue(annotation, member, null);
    }

    @Override
    public OptionalDouble doubleValue(Class<? extends Annotation> annotation, String member) {
        return doubleValue(annotation, member, null);
    }

    /**
     * Retrieve the double value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The double value
     */
    @Override
    @Internal
    public OptionalDouble doubleValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            Object v = getRawSingleValue(repeatableTypeName, VALUE_MEMBER, valueMapper);
            if (v instanceof AnnotationValue<?> annotationValue) {
                return annotationValue.doubleValue(member, valueMapper);
            }
            return OptionalDouble.empty();
        } else {
            return doubleValue(annotation.getName(), member);
        }
    }

    /**
     * Retrieve the double value and optionally map its value.
     *
     * @param annotation  The annotation
     * @param member      The member
     * @param valueMapper The value mapper
     * @return The double value
     */
    @Override
    @Internal
    public OptionalDouble doubleValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        Object rawValue = getRawSingleValue(annotation, member, valueMapper);
        if (rawValue instanceof Number number) {
            return OptionalDouble.of(number.doubleValue());
        } else if (rawValue instanceof CharSequence) {
            final String str = rawValue.toString();
            if (StringUtils.isNotEmpty(str)) {
                try {
                    final double i = Double.parseDouble(str);
                    return OptionalDouble.of(i);
                } catch (NumberFormatException e) {
                    throw new ConfigurationException("Invalid value [" + str + "] of member [" + member + "] of annotation [" + annotation + "]: " + e.getMessage(), e);
                }
            }

        }
        return OptionalDouble.empty();
    }

    @Override
    public <T> Optional<T> getValue(Class<? extends Annotation> annotation, String member, Class<T> requiredType) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        ArgumentUtils.requireNonNull("requiredType", requiredType);

        String repeatableTypeName = findRepeatableAnnotationContainerForLookup(annotation.getName());
        if (repeatableTypeName != null) {
            List<? extends AnnotationValue<? extends Annotation>> values = getAnnotationValuesByType(annotation);
            if (!values.isEmpty()) {
                return values.iterator().next().get(member, requiredType);
            } else {
                return Optional.empty();
            }
        } else {
            return getValue(annotation.getName(), member, requiredType);
        }
    }

    @Override
    public <T> Optional<T> getValue(String annotation, String member, Argument<T> requiredType) {
        return getValue(annotation, member, requiredType, null);
    }

    /**
     * Resolves the given value performing type conversion as necessary.
     *
     * @param annotation   The annotation
     * @param member       The member
     * @param requiredType The required type
     * @param valueMapper  The value mapper
     * @param <T>          The generic type
     * @return The resolved value
     */
    @Override
    public <T> Optional<T> getValue(String annotation, String member, Argument<T> requiredType, @Nullable Function<Object, Object> valueMapper) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        ArgumentUtils.requireNonNull("requiredType", requiredType);
        Optional<T> resolved = Optional.empty();
        boolean found = false;
        if (allAnnotations != null && StringUtils.isNotEmpty(annotation)) {
            Map<CharSequence, Object> values = allAnnotations.get(annotation);
            if (values != null) {
                found = true;
                Object rawValue = values.get(member);
                if (rawValue != null) {
                    if (valueMapper != null) {
                        rawValue = valueMapper.apply(rawValue);
                    }
                    resolved = ConversionService.SHARED.convert(rawValue, requiredType);
                }
            } else if (allStereotypes != null) {
                values = allStereotypes.get(annotation);
                if (values != null) {
                    found = true;
                    Object rawValue = values.get(member);
                    if (rawValue != null) {
                        if (valueMapper != null) {
                            rawValue = valueMapper.apply(rawValue);
                        }
                        resolved = ConversionService.SHARED.convert(rawValue, requiredType);
                    }
                }
            }
        }
        if (resolved.isEmpty() && (found || (getClass() != DefaultAnnotationMetadata.class && hasStereotype(annotation))
            || (declaredAnnotations != allAnnotations && hasDeclaredAnnotation(annotation)))) {
            return getDefaultValue(annotation, member, requiredType);
        }
        return resolved;
    }

    @Override
    public <T> Optional<T> getDefaultValue(String annotation, String member, Class<T> requiredType) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        ArgumentUtils.requireNonNull("requiredType", requiredType);

        Map<CharSequence, Object> defaultValues = getDefaultValues(annotation);
        final Object v = defaultValues.get(member);
        if (v == null) {
            return Optional.empty();
        }
        if (requiredType.isInstance(v)) {
            return (Optional<T>) Optional.of(v);
        }
        return ConversionService.SHARED.convert(v, requiredType);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getAnnotationValuesByType(@Nullable Class<T> annotationType) {
        if (annotationType == null) {
            return List.of();
        }
        if (allAnnotations == null && allStereotypes == null && getClass() == DefaultAnnotationMetadata.class) {
            return List.of();
        }
        final String annotationTypeName = annotationType.getName();
        ConcurrentHashMap<String, List> cache = annotationValuesByType;
        int version = AnnotationMetadataSupport.getRepeatableAnnotationsVersion();
        if (cache != NO_CACHED_VALUES) {
            if (version != annotationValuesByTypeVersion) {
                // a name registered as repeatable since, by a class initialized after the lookup, can now have occurrences
                annotationValuesByType = NO_CACHED_VALUES;
                annotationValuesByTypeVersion = version;
                cache = NO_CACHED_VALUES;
            } else {
                List<AnnotationValue<T>> cached = cache.get(annotationTypeName);
                if (cached != null) {
                    return cached;
                }
            }
        }
        String repeatableTypeName = findRepeatableAnnotationContainerInternal(annotationTypeName);
        List<AnnotationValue<T>> results = resolveAnnotationValuesByName(annotationTypeName, repeatableTypeName, allAnnotations, allStereotypes, true);
        if (repeatableTypeName != null && getClass() != DefaultAnnotationMetadata.class) {
            return results;
        }
        List<AnnotationValue<T>> toCache = results.isEmpty() ? List.of() : List.copyOf(results);
        if (cache == NO_CACHED_VALUES) {
            // Record the version before publishing the new map so concurrent registrations invalidate it
            annotationValuesByTypeVersion = version;
            cache = new ConcurrentHashMap<>(2);
            annotationValuesByType = cache;
        }
        cache.put(annotationTypeName, toCache);
        return toCache;
    }

    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getAnnotationValuesByName(String annotationType) {
        if (annotationType == null) {
            return List.of();
        }
        if (allAnnotations == null && allStereotypes == null && getClass() == DefaultAnnotationMetadata.class) {
            return List.of();
        }
        return resolveAnnotationValuesByName(annotationType, findRepeatableAnnotationContainerInternal(annotationType), allAnnotations, allStereotypes, false);
    }

    protected <T extends Annotation> AnnotationValue<T> newAnnotationValue(String annotationType, Map<CharSequence, Object> values) {
        return new AnnotationValue<>(annotationType, values, DEFAULT_VALUES_PROVIDER);
    }

    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getDeclaredAnnotationValuesByType(Class<T> annotationType) {
        if (annotationType == null) {
            return List.of();
        }
        String annotationTypeName = annotationType.getName();
        String repeatableTypeName = findRepeatableAnnotationContainerInternal(annotationTypeName);
        if (repeatableTypeName == null) {
            return List.of();
        }
        return resolveAnnotationValuesByName(annotationTypeName, repeatableTypeName, declaredAnnotations, declaredStereotypes, true);
    }

    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getDeclaredAnnotationValuesByName(String annotationType) {
        if (annotationType == null) {
            return List.of();
        }
        return resolveAnnotationValuesByName(annotationType, findRepeatableAnnotationContainerInternal(annotationType), declaredAnnotations, declaredStereotypes, false);
    }

    /**
     * The values of an annotation looked up by name: the occurrences of a repeatable annotation, read from its
     * container, or the single value of a non-repeatable one.
     *
     * @param annotationType     The annotation type name
     * @param repeatableTypeName The resolved repeatable container name, or {@code null}
     * @param sourceAnnotations  The annotations to read, either all of them or only the declared ones
     * @param sourceStereotypes  The stereotypes the container of a repeatable annotation may be among
     * @param stereotypesFirst   Whether occurrences from stereotypes come first, as a lookup by type orders them; a lookup by name lists the declared ones first
     * @param <T>                The annotation type
     * @return The values, empty when the annotation is not present
     */
    private <T extends Annotation> List<AnnotationValue<T>> resolveAnnotationValuesByName(String annotationType,
                                                                                          @Nullable String repeatableTypeName,
                                                                                          @Nullable Map<String, Map<CharSequence, Object>> sourceAnnotations,
                                                                                          @Nullable Map<String, Map<CharSequence, Object>> sourceStereotypes,
                                                                                          boolean stereotypesFirst) {
        List<AnnotationValue<T>> results = null;
        boolean directFirst = true;
        if (repeatableTypeName != null) {
            // the first map gives the leading occurrences
            Map<String, Map<CharSequence, Object>> leading = stereotypesFirst ? sourceStereotypes : sourceAnnotations;
            Map<String, Map<CharSequence, Object>> trailing = stereotypesFirst ? sourceAnnotations : sourceStereotypes;
            results = resolveRepeatableAnnotations(repeatableTypeName, leading, trailing);
            directFirst = directLeads(annotationType, repeatableTypeName);
        }
        // Metadata compiled without a container declaration can store an occurrence alongside a newer container.
        Map<CharSequence, Object> direct = sourceAnnotations == null ? null : sourceAnnotations.get(annotationType);
        if (direct == null && repeatableTypeName != null && sourceStereotypes != null) {
            direct = sourceStereotypes.get(annotationType);
        }
        if (direct != null) {
            List<AnnotationValue<T>> values = List.of(newAnnotationValue(annotationType, direct));
            if (results == null || results.isEmpty()) {
                return values;
            }
            return directFirst ? CollectionUtils.concat(values, results) : CollectionUtils.concat(results, values);
        }
        return results == null ? List.of() : results;
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T extends Annotation> T[] synthesizeAnnotationsByType(Class<T> annotationClass) {
        if (annotationClass == null) {
            return (T[]) AnnotationUtil.ZERO_ANNOTATIONS;
        }
        return getAnnotationValuesByType(annotationClass).stream()
                .map(entries -> AnnotationMetadataSupport.buildAnnotation(annotationClass, entries))
                .toArray(value -> (T[]) Array.newInstance(annotationClass, value));
    }

    @Override
    public <T extends Annotation> T[] synthesizeDeclaredAnnotationsByType(Class<T> annotationClass) {
        if (annotationClass == null) {
            return (T[]) AnnotationUtil.ZERO_ANNOTATIONS;
        }
        return getAnnotationValuesByType(annotationClass).stream()
                .map(entries -> AnnotationMetadataSupport.buildAnnotation(annotationClass, entries))
                .toArray(value -> (T[]) Array.newInstance(annotationClass, value));
    }

    @Override
    public boolean isEmpty() {
        return allAnnotations == null || allAnnotations.isEmpty();
    }

    @Override
    public boolean hasDeclaredAnnotation(@Nullable String annotation) {
        return declaredAnnotations != null && StringUtils.isNotEmpty(annotation) && declaredAnnotations.containsKey(annotation);
    }

    @Override
    public boolean hasAnnotation(@Nullable String annotation) {
        if (allAnnotations != null && StringUtils.isNotEmpty(annotation) && allAnnotations.containsKey(annotation)) {
            return true;
        }
        // The same map when the metadata declares everything it has: no second lookup, unless a subclass may answer
        // the declared lookup from elsewhere
        return (declaredAnnotations != allAnnotations || getClass() != DefaultAnnotationMetadata.class)
            && hasDeclaredAnnotation(annotation);
    }

    @Override
    public boolean hasStereotype(@Nullable String annotation) {
        return hasAnnotation(annotation) || (allStereotypes != null && StringUtils.isNotEmpty(annotation) && allStereotypes.containsKey(annotation));
    }

    @Override
    public boolean hasStereotype(@Nullable Class<? extends Annotation> annotation) {
        if (annotation != null) {
            if (hasStereotype(annotation.getName())) {
                return true;
            }
            String repeatableAnnotationContainer = findRepeatableAnnotationContainerInternal(annotation.getName());
            if (repeatableAnnotationContainer != null) {
                return hasStereotype(repeatableAnnotationContainer);
            }
            return false;
        }
        return false;
    }

    @Override
    public boolean hasDeclaredStereotype(@Nullable String annotation) {
        return hasDeclaredAnnotation(annotation) || (declaredStereotypes != null && StringUtils.isNotEmpty(annotation) && declaredStereotypes.containsKey(annotation));
    }

    @Override
    public boolean hasAnnotation(@Nullable Class<? extends Annotation> annotation) {
        if (annotation != null) {
            if (hasAnnotation(annotation.getName())) {
                return true;
            }
            String repeatableAnnotationContainer = findRepeatableAnnotationContainerInternal(annotation.getName());
            if (repeatableAnnotationContainer != null) {
                return hasAnnotation(repeatableAnnotationContainer);
            }
            return false;
        }
        return false;
    }

    @Override
    public boolean hasDeclaredStereotype(@Nullable Class<? extends Annotation> stereotype) {
        if (stereotype != null) {
            if (hasDeclaredStereotype(stereotype.getName())) {
                return true;
            }
            String repeatableAnnotationContainer = findRepeatableAnnotationContainerInternal(stereotype.getName());
            if (repeatableAnnotationContainer != null) {
                return hasDeclaredStereotype(repeatableAnnotationContainer);
            }
            return false;
        }
        return false;
    }

    @Override
    public boolean hasDeclaredAnnotation(@Nullable Class<? extends Annotation> annotation) {
        if (annotation != null) {
            if (hasDeclaredAnnotation(annotation.getName())) {
                return true;
            }
            String repeatableAnnotationContainer = findRepeatableAnnotationContainerInternal(annotation.getName());
            if (repeatableAnnotationContainer != null) {
                return hasDeclaredAnnotation(repeatableAnnotationContainer);
            }
            return false;
        }
        return false;
    }

    @Override
    public Optional<Class<? extends Annotation>> getAnnotationTypeByStereotype(@Nullable String stereotype) {
        if (stereotype == null) {
            return Optional.empty();
        }
        if (annotationsByStereotype != null) {
            List<String> annotations = annotationsByStereotype.get(stereotype);
            if (CollectionUtils.isNotEmpty(annotations)) {
                return getAnnotationType(annotations.get(0));
            }
        }
        if (allAnnotations != null && allAnnotations.containsKey(stereotype)) {
            return getAnnotationType(stereotype);
        }
        if (declaredAnnotations != null && declaredAnnotations.containsKey(stereotype)) {
            return getAnnotationType(stereotype);
        }
        return Optional.empty();
    }

    @Override
    public Optional<String> getAnnotationNameByStereotype(@Nullable String stereotype) {
        if (stereotype == null) {
            return Optional.empty();
        }
        if (annotationsByStereotype != null) {
            List<String> annotations = annotationsByStereotype.get(stereotype);
            if (CollectionUtils.isNotEmpty(annotations)) {
                return Optional.of(annotations.get(0));
            }
        }
        if (allAnnotations != null && allAnnotations.containsKey(stereotype)) {
            return Optional.of(stereotype);
        }
        if (declaredAnnotations != null && declaredAnnotations.containsKey(stereotype)) {
            return Optional.of(stereotype);
        }
        return Optional.empty();
    }

    @Override
    public List<String> getAnnotationNamesByStereotype(@Nullable String stereotype) {
        if (stereotype == null) {
            return List.of();
        }
        if (annotationsByStereotype != null) {
            List<String> annotations = annotationsByStereotype.get(stereotype);
            if (annotations != null) {
                return Collections.unmodifiableList(annotations);
            }
        }
        if (allAnnotations != null && allAnnotations.containsKey(stereotype)) {
            return List.of(stereotype);
        }
        if (declaredAnnotations != null && declaredAnnotations.containsKey(stereotype)) {
            return List.of(stereotype);
        }
        return List.of();
    }

    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getAnnotationValuesByStereotype(@Nullable String stereotype) {
        if (stereotype == null) {
            return List.of();
        }
        if (annotationsByStereotype != null) {
            List<String> annotations = annotationsByStereotype.get(stereotype);
            if (annotations != null && annotations.size() == 1) {
                String annotation = annotations.get(0);
                if (findRepeatableAnnotationContainerInternal(annotation) == null) {
                    // One annotation: no list to build and wrap
                    return Collections.singletonList(getAnnotation(annotation));
                }
            }
            if (annotations != null) {
                List<AnnotationValue<T>> result = new ArrayList<>(annotations.size());
                for (String annotation : annotations) {
                    String repeatableTypeName = findRepeatableAnnotationContainerInternal(annotation);
                    if (repeatableTypeName != null) {
                        result.addAll(this.<T>getAnnotationValuesByName(annotation));
                    } else {
                        result.add(getAnnotation(annotation));
                    }
                }
                return Collections.unmodifiableList(result);
            }
        }
        if (allAnnotations != null) {
            return getAnnotationValuesByName(stereotype);
        }
        if (declaredAnnotations != null) {
            return getDeclaredAnnotationValuesByName(stereotype);
        }
        return List.of();
    }

    @Override
    public Set<String> getAnnotationNames() {
        if (allAnnotations != null) {
            return Collections.unmodifiableSet(allAnnotations.keySet());
        }
        return Set.of();
    }

    @Override
    public Set<String> getStereotypeAnnotationNames() {
        if (allStereotypes != null) {
            return Collections.unmodifiableSet(allStereotypes.keySet());
        }
        return Set.of();
    }

    @Override
    public Set<String> getDeclaredStereotypeAnnotationNames() {
        if (declaredStereotypes != null) {
            return Collections.unmodifiableSet(declaredStereotypes.keySet());
        }
        return Set.of();
    }

    @Override
    public Set<String> getDeclaredAnnotationNames() {
        if (declaredAnnotations != null) {
            return Collections.unmodifiableSet(declaredAnnotations.keySet());
        }
        return Set.of();
    }

    @Override
    public List<String> getDeclaredAnnotationNamesByStereotype(@Nullable String stereotype) {
        if (stereotype == null) {
            return List.of();
        }
        if (annotationsByStereotype != null) {
            List<String> annotations = annotationsByStereotype.get(stereotype);
            if (annotations != null) {
                annotations = new ArrayList<>(annotations);
                if (declaredAnnotations != null) {
                    annotations.removeIf(s -> !containsAnnotation(declaredAnnotations, s));
                    return Collections.unmodifiableList(annotations);
                } else {
                    // no declared
                    return List.of();
                }
            }
        }
        if (declaredAnnotations != null && containsAnnotation(declaredAnnotations, stereotype)) {
            return List.of(stereotype);
        }
        return List.of();
    }

    @Override
    public Optional<Class<? extends Annotation>> getAnnotationType(String name) {
        return AnnotationMetadataSupport.getAnnotationType(name);
    }

    @Override
    public Optional<Class<? extends Annotation>> getAnnotationType(String name, ClassLoader classLoader) {
        return AnnotationMetadataSupport.getAnnotationType(name, classLoader);
    }

    @SuppressWarnings("Duplicates")
    @Override
    public <T extends Annotation> Optional<AnnotationValue<T>> findAnnotation(String annotation) {
        return Optional.ofNullable(getAnnotation(annotation));
    }

    @SuppressWarnings("Duplicates")
    @Override
    public <T extends Annotation> @Nullable AnnotationValue<T> getAnnotation(String annotation) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        if (allAnnotations == null || StringUtils.isEmpty(annotation)) {
            return null;
        }
        Map<CharSequence, Object> values = allAnnotations.get(annotation);
        if (values != null) {
            return newAnnotationValue(annotation, values);
        }
        if (allStereotypes != null) {
            values = allStereotypes.get(annotation);
            if (values != null) {
                return newAnnotationValue(annotation, values);
            }
        }
        if (findRepeatableAnnotationContainerInternal(annotation) == null) {
            return null;
        }
        List<AnnotationValue<T>> repeated = getAnnotationValuesByName(annotation);
        return repeated.isEmpty() ? null : repeated.get(0);
    }

    /**
     * The annotation value, for an annotation known not to be repeatable: {@link #getAnnotation(String)} without
     * the repeatable container lookup.
     *
     * @param annotation The annotation name
     * @param <T> The annotation type
     * @return The annotation value or {@code null}
     */
    @Nullable
    <T extends Annotation> AnnotationValue<T> getNonRepeatableAnnotation(String annotation) {
        if (allAnnotations == null) {
            return null;
        }
        Map<CharSequence, Object> values = allAnnotations.get(annotation);
        if (values == null && allStereotypes != null) {
            values = allStereotypes.get(annotation);
        }
        return values != null ? newAnnotationValue(annotation, values) : null;
    }

    @Override
    public <T extends Annotation> @Nullable AnnotationValue<T> getAnnotation(Class<T> annotationClass) {
        ArgumentUtils.requireNonNull("annotationClass", annotationClass);
        // As findAnnotation(Class), without creating an Optional to unwrap
        if (isRepeatableAnnotation(annotationClass)) {
            List<AnnotationValue<T>> values = getAnnotationValuesByType(annotationClass);
            return values.isEmpty() ? null : values.get(0);
        }
        return getNonRepeatableAnnotation(annotationClass.getName());
    }

    @SuppressWarnings("Duplicates")
    @Override
    public <T extends Annotation> Optional<AnnotationValue<T>> findDeclaredAnnotation(String annotation) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        if (declaredAnnotations == null || StringUtils.isEmpty(annotation)) {
            return Optional.empty();
        }
        Map<CharSequence, Object> values = declaredAnnotations.get(annotation);
        if (values != null) {
            return Optional.of(newAnnotationValue(annotation, values));
        }
        if (declaredStereotypes != null) {
            values = declaredStereotypes.get(annotation);
            if (values != null) {
                return Optional.of(newAnnotationValue(annotation, values));
            }
        }
        return firstRepeatedValue(getDeclaredAnnotationValuesByName(annotation));
    }

    /**
     * The value a repeatable annotation answers with when it is looked up as a single one: the first of the
     * repeated values, which is what the {@link AnnotationMetadata} {@code Class} overloads return.
     *
     * @param values The repeated values, empty when the annotation is not repeatable or not present
     * @param <T>    The annotation type
     * @return The first value, if any
     */
    private <T extends Annotation> Optional<AnnotationValue<T>> firstRepeatedValue(List<AnnotationValue<T>> values) {
        if (values.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(values.get(0));
    }

    @Override
    public <T> OptionalValues<T> getValues(String annotation, Class<T> valueType) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("valueType", valueType);
        if (allAnnotations == null || StringUtils.isEmpty(annotation)) {
            return OptionalValues.empty();
        }
        Map<CharSequence, Object> values = allAnnotations.get(annotation);
        if (values != null) {
            return OptionalValues.of(valueType, values);
        }
        if (allStereotypes != null) {
            values = allStereotypes.get(annotation);
            if (values != null) {
                return OptionalValues.of(valueType, values);
            }
        }
        return OptionalValues.empty();
    }

    @Override
    public Map<CharSequence, Object> getValues(String annotation) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        if (allAnnotations == null || StringUtils.isEmpty(annotation)) {
            return Collections.emptyMap();
        }
        Map<CharSequence, Object> values = allAnnotations.get(annotation);
        if (values != null) {
            return Collections.unmodifiableMap(values);
        }
        if (allStereotypes != null) {
            values = allStereotypes.get(annotation);
            if (values != null) {
                return Collections.unmodifiableMap(values);
            }
        }
        return Collections.emptyMap();
    }

    @Override
    public <T> Optional<T> getDefaultValue(String annotation, String member, Argument<T> requiredType) {
        ArgumentUtils.requireNonNull("annotation", annotation);
        ArgumentUtils.requireNonNull("member", member);
        ArgumentUtils.requireNonNull("requiredType", requiredType);
        // Note this method should never reference the "annotationDefaultValues" field, which is used only at compile time
        Map<CharSequence, Object> defaultValues = getDefaultValues(annotation);
        Object value = defaultValues.get(member);
        if (value != null) {
            return ConversionService.SHARED.convert(value, requiredType);
        }
        return Optional.empty();
    }

    @Override
    public boolean isRepeatableAnnotation(Class<? extends Annotation> annotation) {
        return isRepeatableAnnotation(annotation.getName());
    }

    @Override
    public boolean isRepeatableAnnotation(String annotation) {
        return findRepeatableAnnotationContainerInternal(annotation) != null;
    }

    @Override
    public Optional<String> findRepeatableAnnotation(Class<? extends Annotation> annotation) {
        return findRepeatableAnnotation(annotation.getName());
    }

    @Override
    public Optional<String> findRepeatableAnnotation(String annotation) {
        return Optional.ofNullable(findRepeatableAnnotationContainerInternal(annotation));
    }

    @Override
    public AnnotationMetadata copyAnnotationMetadata() {
        return clone();
    }

    @Override
    public DefaultAnnotationMetadata clone() {
        DefaultAnnotationMetadata cloned = new DefaultAnnotationMetadata(
                declaredAnnotations != null ? cloneMapOfMapValue(declaredAnnotations) : null,
                declaredStereotypes != null ? cloneMapOfMapValue(declaredStereotypes) : null,
                allStereotypes != null ? cloneMapOfMapValue(allStereotypes) : null,
                allAnnotations != null ? cloneMapOfMapValue(allAnnotations) : null,
                annotationsByStereotype != null ? cloneMapOfListValue(annotationsByStereotype) : null,
                hasPropertyExpressions,
                hasEvaluatedExpressions
        );
        return cloned;
    }

    protected final <X, Y, K> Map<K, Map<X, Y>> cloneMapOfMapValue(Map<K, Map<X, Y>> toClone) {
        Map<K, Map<X, Y>> result = LinkedHashMap.newLinkedHashMap(toClone.size());
        for (Map.Entry<K, Map<X, Y>> entry : toClone.entrySet()) {
            result.put(entry.getKey(), cloneMap(entry.getValue()));
        }
        return result;
    }

    protected final <K, V> Map<K, List<V>> cloneMapOfListValue(Map<K, List<V>> toClone) {
        Map<K, List<V>> result = LinkedHashMap.newLinkedHashMap(toClone.size());
        for (Map.Entry<K, List<V>> entry : toClone.entrySet()) {
            result.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    protected final <K, V> Map<K, V> cloneMap(Map<K, V> map) {
        Map<K, V> result = HashMap.newHashMap(map.size());
        for (Map.Entry<K, V> entry : map.entrySet()) {
            V val = entry.getValue();
            if (val instanceof Set<?> set) {
                val = (V) new LinkedHashSet<>(set);
            }
            result.put(entry.getKey(), val);
        }
        return result;
    }

    /**
     * Registers annotation default values. Used by generated byte code. DO NOT REMOVE.
     *
     * @param annotation    The annotation name
     * @param defaultValues The default values
     */
    @SuppressWarnings("unused")
    @Internal
    @UsedByGeneratedCode
    public static void registerAnnotationDefaults(String annotation, Map<CharSequence, Object> defaultValues) {
        AnnotationMetadataSupport.registerDefaultValues(annotation, defaultValues);
    }

    /**
     * Registers annotation default values. Used by generated byte code. DO NOT REMOVE.
     *
     * @param annotation    The annotation name
     * @param defaultValues The default values
     */
    @SuppressWarnings("unused")
    @Internal
    @UsedByGeneratedCode
    public static void registerAnnotationDefaults(AnnotationClassValue<?> annotation, Map<CharSequence, Object> defaultValues) {
        AnnotationMetadataSupport.registerDefaultValues(annotation, defaultValues);
    }

    /**
     * Registers annotation default values. Used by generated byte code. DO NOT REMOVE.
     *
     * @param annotation The annotation
     */
    @SuppressWarnings("unused")
    @Internal
    @UsedByGeneratedCode
    public static void registerAnnotationType(AnnotationClassValue<?> annotation) {
        AnnotationMetadataSupport.registerAnnotationType(annotation);
    }

    /**
     * Registers repeatable annotations. Annotation container -> annotations item. Used by generated byte code. DO NOT REMOVE.
     *
     * @param repeatableAnnotations The annotation
     */
    @SuppressWarnings("unused")
    @Internal
    @UsedByGeneratedCode
    public static void registerRepeatableAnnotations(Map<String, String> repeatableAnnotations) {
        AnnotationMetadataSupport.registerRepeatableAnnotations(repeatableAnnotations);
    }

    /**
     * Dump the values.
     */
    @SuppressWarnings("unused")
    @Internal
    void dump() {
        System.out.println("declaredAnnotations = " + declaredAnnotations);
        System.out.println("declaredStereotypes = " + declaredStereotypes);
        System.out.println("allAnnotations = " + allAnnotations);
        System.out.println("allStereotypes = " + allStereotypes);
        System.out.println("annotationsByStereotype = " + annotationsByStereotype);
    }

    @Nullable
    private <T extends Annotation> List<AnnotationValue<T>> resolveRepeatableAnnotations(@Nullable String repeatableTypeName,
                                                                                         @Nullable
                                                                                         Map<String, Map<CharSequence, Object>> sourceStereotypes,
                                                                                         @Nullable
                                                                                         Map<String, Map<CharSequence, Object>> sourceAnnotations) {
        if (getClass() != DefaultAnnotationMetadata.class && !hasStereotype(repeatableTypeName)) {
            // A subclass may fill the maps while it answers, so it is asked before they are read
            return null;
        }
        Map<CharSequence, Object> annotationValues = sourceAnnotations != null ? sourceAnnotations.get(repeatableTypeName) : null;
        Map<CharSequence, Object> stereotypeValues = sourceStereotypes != null ? sourceStereotypes.get(repeatableTypeName) : null;
        // Found in a map that hasStereotype consults: it would answer true, so skip it
        boolean present = StringUtils.isNotEmpty(repeatableTypeName)
            && (annotationValues != null && isStereotypeSource(sourceAnnotations)
                || stereotypeValues != null && isStereotypeSource(sourceStereotypes));
        if (!present && getClass() == DefaultAnnotationMetadata.class && !hasStereotype(repeatableTypeName)) {
            return null;
        }
        List<AnnotationValue<T>> results = collectResult(null, annotationValues);
        results = collectResult(results, stereotypeValues);
        return results == null ? List.of() : results;
    }

    /**
     * @param source The annotations or stereotypes
     * @return Whether {@link #hasStereotype(String)} consults the map, for metadata that does not override it
     */
    private boolean isStereotypeSource(@Nullable Map<String, Map<CharSequence, Object>> source) {
        return getClass() == DefaultAnnotationMetadata.class
            && (source == allAnnotations || source == declaredAnnotations || source == allStereotypes);
    }

    @Nullable
    private Object getRawSingleValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        Object rawValue = ArrayUtils.firstElement(getRawValue(annotation, member));
        if (valueMapper != null && rawValue instanceof CharSequence) {
            return valueMapper.apply(rawValue);
        } else {
            return rawValue;
        }
    }

    @Nullable
    private Object getRawValue(String annotation, String member) {
        if (allAnnotations == null || StringUtils.isEmpty(annotation)) {
            return null;
        }
        Map<CharSequence, Object> values = allAnnotations.get(annotation);
        if (values != null) {
            return values.get(member);
        }
        if (allStereotypes != null) {
            values = allStereotypes.get(annotation);
            if (values != null) {
                return values.get(member);
            }
        }
        // a repeatable is stored under its container, so read the member off the first repeated value,
        // which is the one the Class overloads answer with; a miss on any other annotation ends here
        if (findRepeatableAnnotationContainerInternal(annotation) == null) {
            return null;
        }
        List<AnnotationValue<Annotation>> repeated = getAnnotationValuesByName(annotation);
        if (repeated.isEmpty()) {
            return null;
        }
        return repeated.get(0).getValues().get(member);
    }

    /**
     * Find annotation's repeatable container.
     * @param annotation The annotation
     * @return the repeatable container or null
     */
    @Nullable
    protected String findRepeatableAnnotationContainerInternal(String annotation) {
        return AnnotationMetadataSupport.getRepeatableAnnotation(annotation);
    }

    @Nullable
    private String findRepeatableAnnotationContainerForLookup(String annotation) {
        String container = findRepeatableAnnotationContainerInternal(annotation);
        if (container == null) {
            return null;
        }
        if (((allAnnotations != null && allAnnotations.containsKey(annotation))
            || (allStereotypes != null && allStereotypes.containsKey(annotation)))
            && directLeads(annotation, container)) {
            return null;
        }
        return container;
    }

    /**
     * Whether an occurrence stored directly comes before the occurrences of its container: it does unless the
     * container is declared here and the direct occurrence is only inherited.
     *
     * @param annotation The annotation stored directly
     * @param container  Its container
     * @return True if the direct occurrence leads
     */
    final boolean directLeads(String annotation, String container) {
        if ((declaredAnnotations != null && declaredAnnotations.containsKey(annotation))
            || (declaredStereotypes != null && declaredStereotypes.containsKey(annotation))) {
            return true;
        }
        return !((declaredAnnotations != null && declaredAnnotations.containsKey(container))
            || (declaredStereotypes != null && declaredStereotypes.containsKey(container)));
    }

    /**
     * Whether the annotation is present in the given map, either under its own name or, for a repeatable
     * annotation, under the name of its container (the form in which repeated values are stored).
     *
     * @param annotations The annotations or stereotypes, keyed by name
     * @param annotation  The annotation name
     * @return True if present
     */
    private boolean containsAnnotation(Map<String, Map<CharSequence, Object>> annotations, String annotation) {
        if (annotations.containsKey(annotation)) {
            return true;
        }
        String repeatableContainer = findRepeatableAnnotationContainerInternal(annotation);
        return repeatableContainer != null && annotations.containsKey(repeatableContainer);
    }

    @Nullable
    private <T extends Annotation> List<AnnotationValue<T>> collectResult(@Nullable List<AnnotationValue<T>> results, @Nullable Map<CharSequence, Object> values) {
        if (values != null) {
            Object v = values.get(AnnotationMetadata.VALUE_MEMBER);
            if (v instanceof AnnotationValue<?>[] avs) {
                List<AnnotationValue<T>> result = (List) Arrays.asList(avs);
                if (results == null) {
                    return result;
                } else {
                    return CollectionUtils.concat(results, result);
                }
            } else if (v instanceof Collection<?> c) {
                List<AnnotationValue<T>> result = new ArrayList<>(c.size());
                for (Object o : c) {
                    if (o instanceof io.micronaut.core.annotation.AnnotationValue<?> av) {
                        result.add((AnnotationValue<T>) av);
                    }
                }
                if (results == null) {
                    return result;
                } else {
                    return CollectionUtils.concat(results, result);
                }
            }
        }
        return results;
    }
}
