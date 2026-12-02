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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArrayUtils;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.value.OptionalValues;

import java.lang.annotation.Annotation;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.RandomAccess;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Stream;

import static io.micronaut.core.util.StringUtils.EMPTY_STRING_ARRAY;

/**
 * Used to represent an annotation metadata hierarchy. The first {@link AnnotationMetadata} instance passed
 * to the constructor represents the annotation metadata that is declared, hence methods like {@link #hasDeclaredAnnotation(String)} will return true for the last annotation metadata passed in the hierarchy.
 *
 * <p>This class is used to internally optimize memory usage and compilation time for classes that declare
 * AOP advice at the type level and where the classes methods typically don't include any annotations and therefore
 * would be wasteful to generate additional annotation metadata classes.</p>
 *
 * @author graemerocher
 * @since 1.3.0
 */
public final class AnnotationMetadataHierarchy implements AnnotationMetadata, EnvironmentAnnotationMetadata, Iterable<AnnotationMetadata> {
    /**
     * Constant to represent an empty hierarchy.
     */
    public static final AnnotationMetadata[] EMPTY_HIERARCHY = {AnnotationMetadata.EMPTY_METADATA, AnnotationMetadata.EMPTY_METADATA};

    private final AnnotationMetadata[] hierarchy;
    private final boolean delegateDeclaredToAllElements;
    private final boolean declaredMetadataOfAllElements;

    /**
     * Default constructor.
     *
     * @param hierarchy The annotation hierarchy
     */
    public AnnotationMetadataHierarchy(AnnotationMetadata... hierarchy) {
        this(false, hierarchy);
    }

    /**
     * Default constructor.
     *
     * @param hierarchy                     The annotation hierarchy
     * @param delegateDeclaredToAllElements The delegate declared to all elements
     */
    @Internal
    public AnnotationMetadataHierarchy(boolean delegateDeclaredToAllElements, AnnotationMetadata... hierarchy) {
        this(delegateDeclaredToAllElements, false, hierarchy);
    }

    /**
     * @param delegateDeclaredToAllElements Whether every element is declared
     * @param declaredMetadataOfAllElements Whether {@link #getDeclaredMetadata()} is this whole hierarchy rather than its first element
     * @param hierarchy The annotation hierarchy
     */
    AnnotationMetadataHierarchy(boolean delegateDeclaredToAllElements, boolean declaredMetadataOfAllElements, AnnotationMetadata... hierarchy) {
        this.delegateDeclaredToAllElements = delegateDeclaredToAllElements;
        this.declaredMetadataOfAllElements = declaredMetadataOfAllElements;
        if (ArrayUtils.isNotEmpty(hierarchy)) {
            ArrayUtils.reverse(hierarchy);
            this.hierarchy = hierarchy;
        } else {
            this.hierarchy = EMPTY_HIERARCHY;
        }
    }

    /**
     * Copy constructor.
     *
     * @param existing Existing
     * @param newChild new child
     */
    private AnnotationMetadataHierarchy(AnnotationMetadata[] existing, AnnotationMetadata newChild) {
        hierarchy = new AnnotationMetadata[existing.length];
        System.arraycopy(existing, 0, hierarchy, 0, existing.length);
        hierarchy[0] = newChild;
        delegateDeclaredToAllElements = false;
        declaredMetadataOfAllElements = false;
    }

    @Override
    public boolean hasPropertyExpressions() {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            if (annotationMetadata.hasPropertyExpressions()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean hasEvaluatedExpressions() {
        for (AnnotationMetadata annotationMetadata: hierarchy) {
            if (annotationMetadata.hasEvaluatedExpressions()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Optional<Class<? extends Annotation>> getAnnotationType(String name) {
        for (AnnotationMetadata metadata : hierarchy) {
            Optional<Class<? extends Annotation>> annotationType = metadata.getAnnotationType(name);
            if (annotationType.isPresent()) {
                return annotationType;
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<Class<? extends Annotation>> getAnnotationType(String name, ClassLoader classLoader) {
        for (AnnotationMetadata metadata : hierarchy) {
            Optional<Class<? extends Annotation>> annotationType = metadata.getAnnotationType(name, classLoader);
            if (annotationType.isPresent()) {
                return annotationType;
            }
        }
        return Optional.empty();
    }

    /**
     * @return The metadata that is actually declared in the element
     */
    @Override
    public AnnotationMetadata getDeclaredMetadata() {
        if (declaredMetadataOfAllElements) {
            // what every level declares, without what a level inherits; the constructor reverses the levels back
            AnnotationMetadata[] declared = new AnnotationMetadata[hierarchy.length];
            for (int i = 0; i < hierarchy.length; i++) {
                declared[hierarchy.length - 1 - i] = declaredOf(hierarchy[i]);
            }
            return new AnnotationMetadataHierarchy(true, true, declared);
        }
        return hierarchy[0];
    }

    /**
     * What a level declares itself: a nested hierarchy, which is not a merge, is narrowed down to its first element
     * and then to its declared view.
     *
     * @param level The level
     * @return The declared metadata of the level
     */
    private static AnnotationMetadata declaredOf(AnnotationMetadata level) {
        AnnotationMetadata declared = level.getDeclaredMetadata();
        // bounded: an implementation may return a new view each time
        for (int i = 0; i < 8 && !(declared instanceof AnnotationMetadataHierarchy merge && merge.declaredMetadataOfAllElements); i++) {
            AnnotationMetadata next = declared.getDeclaredMetadata();
            if (next == declared) {
                break;
            }
            declared = next;
        }
        return declared;
    }

    /**
     * @return Whether the declared accessors treat every element of the hierarchy as declared
     */
    boolean isDelegateDeclaredToAllElements() {
        return delegateDeclaredToAllElements;
    }

    /**
     * @return Whether {@link #getDeclaredMetadata()} is built from what every element declares, rather than being
     * the first element; such a hierarchy is not declared as it is, since an element may hold inherited annotations
     */
    boolean isDeclaredMetadataOfAllElements() {
        return declaredMetadataOfAllElements;
    }

    /**
     * @return The metadata that is actually declared in the element
     */
    public AnnotationMetadata getRootMetadata() {
        return hierarchy[hierarchy.length - 1];
    }

    /**
     * Create a new hierarchy instance from this metadata using this metadata's parents.
     *
     * @param child The child annotation metadata
     * @return A new sibling
     */
    public AnnotationMetadata createSibling(AnnotationMetadata child) {
        if (hierarchy.length > 1) {
            return new AnnotationMetadataHierarchy(hierarchy, child);
        } else {
            return child;
        }
    }

    @Nullable
    @Override
    public <T extends Annotation> T synthesize(Class<T> annotationClass, String sourceAnnotation) {
        if (declaredMetadataOfAllElements) {
            // a merge synthesizes from the merged value, as getAnnotation and synthesizeDeclared read it
            return merge().synthesize(annotationClass, sourceAnnotation);
        }
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final T a = annotationMetadata.synthesize(annotationClass, sourceAnnotation);
            if (a != null) {
                return a;
            }
        }
        return null;
    }

    @Override
    public Annotation[] synthesizeAll() {
        return Stream.of(hierarchy).flatMap(am -> Arrays.stream(am.synthesizeAll())).toArray(Annotation[]::new);
    }

    @Override
    public Annotation[] synthesizeDeclared() {
        return Stream.of(hierarchy).flatMap(am -> Arrays.stream(am.synthesizeDeclared())).toArray(Annotation[]::new);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Annotation> T[] synthesizeAnnotationsByType(Class<T> annotationClass) {
        if (annotationClass == null) {
            return (T[]) AnnotationUtil.ZERO_ANNOTATIONS;
        }
        return Stream.of(hierarchy)
            .flatMap(am -> am.getAnnotationValuesByType(annotationClass).stream())
            .distinct()
            .map(entries -> AnnotationMetadataSupport.buildAnnotation(annotationClass, entries))
            .toArray(value -> (T[]) Array.newInstance(annotationClass, value));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Annotation> T[] synthesizeDeclaredAnnotationsByType(Class<T> annotationClass) {
        if (annotationClass == null) {
            return (T[]) AnnotationUtil.ZERO_ANNOTATIONS;
        }
        return Stream.of(hierarchy)
            .flatMap(am -> am.getAnnotationValuesByType(annotationClass).stream())
            .distinct()
            .map(entries -> AnnotationMetadataSupport.buildAnnotation(annotationClass, entries))
            .toArray(value -> (T[]) Array.newInstance(annotationClass, value));
    }

    @Nullable
    @Override
    public <T extends Annotation> T synthesizeDeclared(Class<T> annotationClass, String sourceAnnotation) {
        if (delegateDeclaredToAllElements) {
            return merge().synthesizeDeclared(annotationClass, sourceAnnotation);
        }
        return hierarchy[0].synthesize(annotationClass, sourceAnnotation);
    }

    /**
     * Synthesizes the annotation from the first element of the hierarchy that declares it, without merging the
     * members of the elements further up. Note that this differs from {@link #findAnnotation(String)}, which
     * completes the members of the nearest occurrence with the members of the occurrences further up.
     *
     * @param annotationClass The annotation class
     * @param <T> The annotation type
     * @return The synthesized annotation or {@code null}
     */
    @Nullable
    @Override
    public <T extends Annotation> T synthesize(Class<T> annotationClass) {
        if (declaredMetadataOfAllElements) {
            // a merge synthesizes from the merged value, as getAnnotation and synthesizeDeclared read it
            return merge().synthesize(annotationClass);
        }
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final T a = annotationMetadata.synthesize(annotationClass);
            if (a != null) {
                return a;
            }
        }
        return null;
    }

    @Nullable
    @Override
    public <T extends Annotation> T synthesizeDeclared(Class<T> annotationClass) {
        if (delegateDeclaredToAllElements) {
            return merge().synthesizeDeclared(annotationClass);
        }
        return hierarchy[0].synthesize(annotationClass);
    }

    /**
     * Finds the annotation by merging the occurrences found in the hierarchy: the members of the nearest
     * occurrence win and the members it does not declare are filled in from the occurrences further up. Note
     * that this differs from {@link #synthesize(Class)} and from the single value reads such as
     * {@link #stringValue(String, String)}, which answer from one element of the hierarchy at a time.
     *
     * @param annotation The annotation name
     * @param <T> The annotation type
     * @return The merged annotation value
     */
    @Override
    public <T extends Annotation> Optional<AnnotationValue<T>> findAnnotation(String annotation) {
        return Optional.ofNullable(getAnnotation(annotation));
    }

    @Override
    public <T extends Annotation> @Nullable AnnotationValue<T> getAnnotation(String annotation) {
        // Each layer checks the repeatable registry only when it misses, so checking it up front costs more than it saves
        AnnotationValue<T> existing = null;
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            existing = mergeValue(annotation, existing, annotationMetadata.getAnnotation(annotation));
        }
        return existing;
    }

    @Override
    public <T extends Annotation> Optional<AnnotationValue<T>> findAnnotation(Class<T> annotationClass) {
        // The default checks repeatability before findAnnotation(String), which would check it again
        return Optional.ofNullable(getAnnotation(annotationClass));
    }

    @Override
    public <T extends Annotation> @Nullable AnnotationValue<T> getAnnotation(Class<T> annotationClass) {
        ArgumentUtils.requireNonNull("annotationClass", annotationClass);
        // As findAnnotation(Class), without creating an Optional to unwrap
        String annotation = annotationClass.getName();
        if (isRepeatableInAnyLayer(annotationClass, annotation)) {
            List<AnnotationValue<T>> values = getAnnotationValuesByType(annotationClass);
            return values.isEmpty() ? null : values.get(0);
        }
        // No layer considers the annotation repeatable, so the layers that are exactly default metadata do not have to
        // check again; a subclass keeps answering through its getAnnotation(String)
        AnnotationValue<T> existing = null;
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            AnnotationValue<T> value = annotationMetadata.getClass() == DefaultAnnotationMetadata.class
                ? ((DefaultAnnotationMetadata) annotationMetadata).getNonRepeatableAnnotation(annotation)
                : annotationMetadata.getAnnotation(annotation);
            existing = mergeValue(annotation, existing, value);
        }
        return existing;
    }

    @Nullable
    private <T extends Annotation> AnnotationValue<T> mergeValue(String annotation,
                                                                 @Nullable AnnotationValue<T> existingValue,
                                                                 @Nullable AnnotationValue<T> newValue) {
        if (newValue == null) {
            return existingValue;
        }
        if (existingValue == null) {
            return newValue;
        }
        final Map<CharSequence, Object> values = newValue.getValues();
        final Map<CharSequence, Object> existing = existingValue.getValues();
        Map<CharSequence, Object> newValues = CollectionUtils.newLinkedHashMap(values.size() + existing.size());
        newValues.putAll(existing);
        for (Map.Entry<CharSequence, Object> entry : values.entrySet()) {
            newValues.putIfAbsent(entry.getKey(), entry.getValue());
        }
        Map<CharSequence, Object> newDefaults = newValue.getDefaultValues();
        Map<CharSequence, Object> existingDefaults = existingValue.getDefaultValues();
        // the stereotypes of the winning occurrence alone, retained when it retained them;
        // getValues() hides the reserved member, so it is put back here
        List<AnnotationValue<?>> stereotypes = existingValue.getStereotypes();
        if (stereotypes != null && existingValue.contains(AnnotationUtil.STEREOTYPES_MEMBER)) {
            newValues.put(AnnotationUtil.STEREOTYPES_MEMBER, stereotypes.toArray(new AnnotationValue<?>[0]));
        }
        return new AnnotationValue<>(
                annotation,
                newValues,
                existingDefaults != null ? existingDefaults : newDefaults,
                existingValue.getRetentionPolicy(),
                stereotypes
        );
    }

    @Override
    public <T extends Annotation> Optional<AnnotationValue<T>> findDeclaredAnnotation(String annotation) {
        if (delegateDeclaredToAllElements) {
            AnnotationValue<T> existing = null;
            for (AnnotationMetadata annotationMetadata : hierarchy) {
                existing = mergeValue(annotation, existing, annotationMetadata.getDeclaredAnnotation(annotation));
            }
            return Optional.ofNullable(existing);
        }
        return hierarchy[0].findDeclaredAnnotation(annotation);
    }

    @Override
    public OptionalDouble doubleValue(Class<? extends Annotation> annotation, String member) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalDouble o = annotationMetadata.doubleValue(annotation, member);
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalDouble.empty();
    }

    @Override
    public String[] stringValues(Class<? extends Annotation> annotation, String member) {
        return stringValues(annotation.getName(), member);
    }

    @Override
    public String[] stringValues(String annotation, String member) {
        String[] values = hierarchy[0].stringValues(annotation, member);
        for (int i = 1; i < hierarchy.length; i++) {
            AnnotationMetadata annotationMetadata = hierarchy[i];
            final String[] moreValues = annotationMetadata.stringValues(annotation, member);
            if (ArrayUtils.isNotEmpty(moreValues)) {
                values = ArrayUtils.concat(values, moreValues);
            }
        }
        return values;
    }

    @Override
    public Optional<Boolean> booleanValue(String annotation, String member) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<Boolean> o = annotationMetadata.booleanValue(annotation, member);
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean isTrue(String annotation, String member) {
        // the nearest level setting the member answers, false included, as for isTrue(Class, String)
        return booleanValue(annotation, member).orElse(false);
    }

    @Override
    public OptionalLong longValue(String annotation, String member) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalLong o = annotationMetadata.longValue(annotation, member);
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalLong.empty();
    }

    @Override
    public Optional<String> stringValue(String annotation, String member) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<String> o = annotationMetadata.stringValue(annotation, member);
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public OptionalInt intValue(String annotation, String member) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalInt o = annotationMetadata.intValue(annotation, member);
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalInt.empty();
    }

    @Override
    public OptionalDouble doubleValue(String annotation, String member) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalDouble o = annotationMetadata.doubleValue(annotation, member);
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalDouble.empty();
    }

    @Override
    public <E extends Enum<E>> Optional<E> enumValue(Class<? extends Annotation> annotation, String member, Class<E> enumType) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<E> o = annotationMetadata.enumValue(annotation, member, enumType);
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> Class<T>[] classValues(String annotation, String member) {
        Class<T>[] single = null;
        List<Class<T>> list = null;
        for (AnnotationMetadata am : hierarchy) {
            Class<T>[] values = am.classValues(annotation, member);
            if (values.length == 0) {
                continue;
            }
            if (single == null && list == null) {
                single = values;
            } else {
                if (list == null && single != null) {
                    list = new ArrayList<>(single.length + values.length);
                    Collections.addAll(list, single);
                    single = null;
                }
                if (list != null) {
                    Collections.addAll(list, values);
                }
            }
        }
        if (list != null) {
            return list.toArray(new Class[0]);
        }
        return single != null ? single : (Class<T>[]) ReflectionUtils.EMPTY_CLASS_ARRAY;
    }

    @Override
    public Optional<Class> classValue(String annotation, String member) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<Class> o = annotationMetadata.classValue(annotation, member);
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public List<String> getDeclaredAnnotationNamesByStereotype(@Nullable String stereotype) {
        if (!delegateDeclaredToAllElements) {
            return hierarchy[0].getDeclaredAnnotationNamesByStereotype(stereotype);
        }
        List<String> single = null;
        AnnotationMetadata singleLayer = null;
        UniqueValues<String> merged = null;
        for (AnnotationMetadata am : hierarchy) {
            List<String> names = am.getDeclaredAnnotationNamesByStereotype(stereotype);
            if (names.isEmpty()) {
                continue;
            }
            if (merged == null) {
                if (single == null) {
                    single = names;
                    singleLayer = am;
                    continue;
                }
                merged = new UniqueValues<>();
                merged.addAll(single);
            }
            merged.addAll(names);
        }
        if (merged != null) {
            return merged.list();
        }
        if (single == null) {
            return List.of();
        }
        if (single.size() == 1 || (singleLayer != null && singleLayer.getClass() == DefaultAnnotationMetadata.class)) {
            return single;
        }
        UniqueValues<String> dedup = new UniqueValues<>();
        dedup.addAll(single);
        return dedup.list();
    }

    @Override
    public List<String> getAnnotationNamesByStereotype(@Nullable String stereotype) {
        List<String> single = null;
        AnnotationMetadata singleLayer = null;
        UniqueValues<String> merged = null;
        for (AnnotationMetadata am : hierarchy) {
            List<String> names = am.getAnnotationNamesByStereotype(stereotype);
            if (names.isEmpty()) {
                continue;
            }
            if (merged == null) {
                if (single == null) {
                    single = names;
                    singleLayer = am;
                    continue;
                }
                merged = new UniqueValues<>();
                merged.addAll(single);
            }
            merged.addAll(names);
        }
        if (merged != null) {
            return merged.list();
        }
        if (single == null) {
            return List.of();
        }
        if (single.size() == 1 || (singleLayer != null && singleLayer.getClass() == DefaultAnnotationMetadata.class)) {
            return single;
        }
        UniqueValues<String> dedup = new UniqueValues<>();
        dedup.addAll(single);
        return dedup.list();
    }

    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getAnnotationValuesByStereotype(@Nullable String stereotype) {
        List<AnnotationValue<T>> single = null;
        UniqueValues<AnnotationValue<T>> merged = null;
        for (AnnotationMetadata am : hierarchy) {
            List<AnnotationValue<T>> values = am.getAnnotationValuesByStereotype(stereotype);
            if (values.isEmpty()) {
                continue;
            }
            if (merged == null) {
                if (single == null) {
                    single = values;
                    continue;
                }
                merged = new UniqueValues<>();
                merged.addAll(single);
            }
            merged.addAll(values);
        }
        if (merged != null) {
            return merged.list();
        }
        if (single == null) {
            return List.of();
        }
        if (single.size() == 1) {
            return single;
        }
        UniqueValues<AnnotationValue<T>> dedup = new UniqueValues<>();
        dedup.addAll(single);
        return dedup.list();
    }

    @Override
    public Set<String> getDeclaredAnnotationNames() {
        if (delegateDeclaredToAllElements) {
            Set<String> set = new HashSet<>();
            for (AnnotationMetadata am : hierarchy) {
                set.addAll(am.getDeclaredAnnotationNames());
            }
            return set;
        }
        return hierarchy[0].getDeclaredAnnotationNames();
    }

    @Override
    public Set<String> getAnnotationNames() {
        Set<String> set = new HashSet<>();
        for (AnnotationMetadata am : hierarchy) {
            set.addAll(am.getAnnotationNames());
        }
        return set;
    }

    @Override
    public Set<String> getStereotypeAnnotationNames() {
        Set<String> set = new HashSet<>();
        for (AnnotationMetadata am : hierarchy) {
            set.addAll(am.getStereotypeAnnotationNames());
        }
        return set;
    }

    @Override
    public Set<String> getDeclaredStereotypeAnnotationNames() {
        if (delegateDeclaredToAllElements) {
            Set<String> set = new HashSet<>();
            for (AnnotationMetadata am : hierarchy) {
                set.addAll(am.getDeclaredStereotypeAnnotationNames());
            }
            return set;
        }
        return hierarchy[0].getDeclaredStereotypeAnnotationNames();
    }

    @Override
    public <T> OptionalValues<T> getValues(String annotation, Class<T> valueType) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalValues<T> values = annotationMetadata.getValues(annotation, valueType);
            if (!values.isEmpty()) {
                return values;
            }
        }
        return OptionalValues.empty();
    }

    @Override
    public <T> Optional<T> getDefaultValue(String annotation, String member, Argument<T> requiredType) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<T> defaultValue = annotationMetadata.getDefaultValue(annotation, member, requiredType);
            if (defaultValue.isPresent()) {
                return defaultValue;
            }
        }
        return Optional.empty();
    }

    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getAnnotationValuesByType(Class<T> annotationType) {
        List<AnnotationValue<T>> single = null;
        UniqueValues<AnnotationValue<T>> merged = null;
        for (AnnotationMetadata am : hierarchy) {
            List<AnnotationValue<T>> values = am.getAnnotationValuesByType(annotationType);
            if (values.isEmpty()) {
                continue;
            }
            if (merged == null) {
                if (single == null) {
                    single = values;
                    continue;
                }
                merged = new UniqueValues<>();
                merged.addAll(single);
            }
            merged.addAll(values);
        }
        if (merged != null) {
            return merged.list();
        }
        if (single == null) {
            return List.of();
        }
        if (single.size() == 1) {
            return single;
        }
        UniqueValues<AnnotationValue<T>> dedup = new UniqueValues<>();
        dedup.addAll(single);
        return dedup.list();
    }

    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getAnnotationValuesByName(String annotationType) {
        if (annotationType == null) {
            return Collections.emptyList();
        }
        return mergeAnnotationValues(annotationType, AnnotationMetadata::getAnnotationValuesByName);
    }

    private <T extends Annotation, V> List<AnnotationValue<T>> mergeAnnotationValues(V annotationType,
                                                                                     BiFunction<AnnotationMetadata, V, List<AnnotationValue<T>>> fn) {
        List<AnnotationValue<T>> single = null;
        UniqueValues<AnnotationValue<T>> merged = null;
        for (AnnotationMetadata am : hierarchy) {
            List<AnnotationValue<T>> values = fn.apply(am, annotationType);
            if (values.isEmpty()) {
                continue;
            }
            if (merged == null) {
                if (single == null) {
                    single = values;
                    continue;
                }
                merged = new UniqueValues<>();
                merged.addAll(single);
            }
            merged.addAll(values);
        }
        if (merged != null) {
            return Collections.unmodifiableList(merged.list());
        }
        if (single == null) {
            return Collections.emptyList();
        }
        if (single.size() == 1) {
            return Collections.unmodifiableList(single);
        }
        UniqueValues<AnnotationValue<T>> dedup = new UniqueValues<>();
        dedup.addAll(single);
        return Collections.unmodifiableList(dedup.list());
    }


    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getDeclaredAnnotationValuesByType(Class<T> annotationType) {
        if (delegateDeclaredToAllElements) {
            return mergeAnnotationValues(annotationType, AnnotationMetadata::getDeclaredAnnotationValuesByType);
        }
        return hierarchy[0].getDeclaredAnnotationValuesByType(annotationType);
    }

    @Override
    public <T extends Annotation> List<AnnotationValue<T>> getDeclaredAnnotationValuesByName(String annotationType) {
        if (delegateDeclaredToAllElements) {
            return mergeAnnotationValues(annotationType, AnnotationMetadata::getDeclaredAnnotationValuesByName);
        }
        return hierarchy[0].getDeclaredAnnotationValuesByName(annotationType);
    }

    @Override
    public boolean hasDeclaredAnnotation(@Nullable String annotation) {
        if (delegateDeclaredToAllElements) {
            for (AnnotationMetadata annotationMetadata : hierarchy) {
                if (annotationMetadata.hasDeclaredAnnotation(annotation)) {
                    return true;
                }
            }
            return false;
        }
        return hierarchy[0].hasDeclaredAnnotation(annotation);
    }

    @Override
    public boolean hasAnnotation(@Nullable String annotation) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            if (annotationMetadata.hasAnnotation(annotation)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean hasStereotype(@Nullable String annotation) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            if (annotationMetadata.hasStereotype(annotation)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean hasDeclaredStereotype(@Nullable String annotation) {
        if (delegateDeclaredToAllElements) {
            for (AnnotationMetadata annotationMetadata : hierarchy) {
                if (annotationMetadata.hasDeclaredStereotype(annotation)) {
                    return true;
                }
            }
            return false;
        }
        return hierarchy[0].hasDeclaredStereotype(annotation);
    }

    @Override
    public <E extends Enum<E>> Optional<E> enumValue(String annotation, String member, Class<E> enumType) {
        return enumValue(annotation, member, enumType, null);
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(String annotation, String member, Class<E> enumType) {
        return enumValues(annotation, member, enumType, null);
    }

    @Override
    public OptionalInt intValue(Class<? extends Annotation> annotation, String member) {
        return intValue(annotation, member, null);
    }

    @Override
    public boolean isFalse(Class<? extends Annotation> annotation, String member) {
        return !booleanValue(annotation, member, null).orElse(false);
    }

    @Override
    public Map<CharSequence, Object> getDefaultValues(String annotation) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Map<CharSequence, Object> defaultValues = annotationMetadata.getDefaultValues(annotation);
            if (!defaultValues.isEmpty()) {
                return defaultValues;
            }
        }
        return Collections.emptyMap();
    }

    @Override
    public <E extends Enum<E>> Optional<E> enumValue(Class<? extends Annotation> annotation, String member, Class<E> enumType, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<E> o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.enumValue(annotation, member, enumType, valueMapper);
            } else {
                o = annotationMetadata.enumValue(annotation, member, enumType);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public <E extends Enum<E>> Optional<E> enumValue(String annotation, String member, Class<E> enumType, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<E> o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.enumValue(annotation, member, enumType, valueMapper);
            } else {
                o = annotationMetadata.enumValue(annotation, member, enumType);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(Class<? extends Annotation> annotation, String member, Class<E> enumType, @Nullable Function<Object, Object> valueMapper) {
        E[] values = hierarchy[0].enumValues(annotation, member, enumType);
        for (int i = 1; i < hierarchy.length; i++) {
            AnnotationMetadata annotationMetadata = hierarchy[i];

            final E[] moreValues = annotationMetadata.enumValues(annotation, member, enumType);
            if (ArrayUtils.isNotEmpty(moreValues)) {
                values = ArrayUtils.concat(values, moreValues);
            }
        }
        return values;
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(String annotation, String member, Class<E> enumType, @Nullable Function<Object, Object> valueMapper) {
        E[] values = hierarchy[0].enumValues(annotation, member, enumType);
        for (int i = 1; i < hierarchy.length; i++) {
            AnnotationMetadata annotationMetadata = hierarchy[i];

            final E[] moreValues = annotationMetadata.enumValues(annotation, member, enumType);
            if (ArrayUtils.isNotEmpty(moreValues)) {
                values = ArrayUtils.concat(values, moreValues);
            }
        }
        return values;
    }

    @Override
    public Optional<Class> classValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<Class> o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.classValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.classValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<Class> classValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<Class> o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.classValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.classValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public OptionalInt intValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalInt o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.intValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.intValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalInt.empty();
    }

    @Override
    public Optional<Boolean> booleanValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<Boolean> o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.booleanValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.booleanValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<Boolean> booleanValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<Boolean> o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.booleanValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.booleanValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public OptionalLong longValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalLong o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.longValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.longValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalLong.empty();
    }

    @Override
    public OptionalLong longValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalLong o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.longValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.longValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalLong.empty();
    }

    @Override
    public OptionalInt intValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalInt o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.intValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.intValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalInt.empty();
    }

    @Override
    public OptionalLong longValue(Class<? extends Annotation> annotation, String member) {
        return longValue(annotation, member, null);
    }

    @Override
    public <E extends Enum<E>> E[] enumValues(Class<? extends Annotation> annotation, String member, Class<E> enumType) {
        return enumValues(annotation, member, enumType, null);
    }

    @Override
    public <T> Class<T>[] classValues(Class<? extends Annotation> annotation, String member) {
        List<Class<T>> list = new ArrayList<>();
        for (AnnotationMetadata am : hierarchy) {
            list.addAll(Arrays.asList(am.classValues(annotation, member)));
        }
        return list.toArray(new Class[0]);
    }

    @Override
    public Optional<Class> classValue(Class<? extends Annotation> annotation, String member) {
        return classValue(annotation, member, null);
    }

    @Override
    public Optional<String> stringValue(Class<? extends Annotation> annotation, String member) {
        return stringValue(annotation, member, null);
    }

    @Override
    public Optional<Boolean> booleanValue(Class<? extends Annotation> annotation, String member) {
        return booleanValue(annotation, member, null);
    }

    @Override
    public boolean isTrue(Class<? extends Annotation> annotation, String member) {
        return isTrue(annotation, member, null);
    }

    @Override
    public boolean isPresent(Class<? extends Annotation> annotation, String member) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            if (annotationMetadata.isPresent(annotation, member)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Optional<String> stringValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<String> o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.stringValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.stringValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public String[] stringValues(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        List<String> strings = new ArrayList<>();
        for (AnnotationMetadata am : hierarchy) {
            if (am instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                strings.addAll(Arrays.asList(environmentAnnotationMetadata.stringValues(annotation, member, valueMapper)));
            } else {
                strings.addAll(Arrays.asList(am.stringValues(annotation, member)));
            }
        }
        return strings.toArray(EMPTY_STRING_ARRAY);
    }

    @Override
    public String[] stringValues(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        List<String> strings = new ArrayList<>();
        for (AnnotationMetadata am : hierarchy) {
            if (am instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                strings.addAll(Arrays.asList(environmentAnnotationMetadata.stringValues(annotation, member, valueMapper)));
            } else {
                strings.addAll(Arrays.asList(am.stringValues(annotation, member)));
            }
        }
        return strings.toArray(EMPTY_STRING_ARRAY);
    }

    @Override
    public Optional<String> stringValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<String> o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.stringValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.stringValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean isTrue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        return booleanValue(annotation, member, valueMapper).orElse(false);
    }

    @Override
    public boolean isTrue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        return booleanValue(annotation, member, valueMapper).orElse(false);
    }

    @Override
    public OptionalDouble doubleValue(Class<? extends Annotation> annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalDouble o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.doubleValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.doubleValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalDouble.empty();
    }

    @Override
    public OptionalDouble doubleValue(String annotation, String member, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final OptionalDouble o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.doubleValue(annotation, member, valueMapper);
            } else {
                o = annotationMetadata.doubleValue(annotation, member);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return OptionalDouble.empty();
    }

    @Override
    public <T> Optional<T> getValue(String annotation, String member, Argument<T> requiredType, @Nullable Function<Object, Object> valueMapper) {
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            final Optional<T> o;
            if (annotationMetadata instanceof EnvironmentAnnotationMetadata environmentAnnotationMetadata) {
                o = environmentAnnotationMetadata.getValue(annotation, member, requiredType, valueMapper);
            } else {
                o = annotationMetadata.getValue(annotation, member, requiredType);
            }
            if (o.isPresent()) {
                return o;
            }
        }
        return Optional.empty();
    }

    @Override
    public Iterator<AnnotationMetadata> iterator() {
        return ArrayUtils.reverseIterator(hierarchy);
    }

    @Override
    public boolean isEmpty() {
        for (AnnotationMetadata metadata : hierarchy) {
            if (!metadata.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean hasAnnotation(@Nullable Class<? extends Annotation> annotation) {
        if (annotation == null) {
            return false;
        }
        String name = annotation.getName();
        boolean anyDefault = false;
        for (AnnotationMetadata metadata : hierarchy) {
            if (metadata.getClass() == DefaultAnnotationMetadata.class) {
                anyDefault = true;
                if (metadata.hasAnnotation(name)) {
                    return true;
                }
            } else if (metadata.hasAnnotation(annotation)) {
                return true;
            }
        }
        if (anyDefault) {
            String container = AnnotationMetadataSupport.getRepeatableAnnotation(name);
            if (container != null) {
                for (AnnotationMetadata metadata : hierarchy) {
                    if (metadata.getClass() == DefaultAnnotationMetadata.class && metadata.hasAnnotation(container)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public boolean hasStereotype(@Nullable Class<? extends Annotation> annotation) {
        if (annotation == null) {
            return false;
        }
        String name = annotation.getName();
        boolean anyDefault = false;
        for (AnnotationMetadata metadata : hierarchy) {
            if (metadata.getClass() == DefaultAnnotationMetadata.class) {
                anyDefault = true;
                if (metadata.hasStereotype(name)) {
                    return true;
                }
            } else if (metadata.hasStereotype(annotation)) {
                return true;
            }
        }
        if (anyDefault) {
            String container = AnnotationMetadataSupport.getRepeatableAnnotation(name);
            if (container != null) {
                for (AnnotationMetadata metadata : hierarchy) {
                    if (metadata.getClass() == DefaultAnnotationMetadata.class && metadata.hasStereotype(container)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Override
    public boolean hasDeclaredAnnotation(@Nullable Class<? extends Annotation> annotation) {
        if (delegateDeclaredToAllElements) {
            for (AnnotationMetadata metadata : hierarchy) {
                if (metadata.hasDeclaredAnnotation(annotation)) {
                    return true;
                }
            }
            return false;
        }
        return hierarchy[0].hasDeclaredAnnotation(annotation);
    }

    @Override
    public boolean hasDeclaredStereotype(@Nullable Class<? extends Annotation> stereotype) {
        if (delegateDeclaredToAllElements) {
            for (AnnotationMetadata metadata : hierarchy) {
                if (metadata.hasDeclaredStereotype(stereotype)) {
                    return true;
                }
            }
            return false;
        }
        return hierarchy[0].hasDeclaredStereotype(stereotype);
    }

    /**
     * {@link #isRepeatableAnnotation(Class)}, asking the shared registry once for all the layers that are exactly
     * {@link DefaultAnnotationMetadata}, since that is all such a layer asks.
     *
     * @param annotationClass The annotation
     * @param annotation      The annotation name
     * @return Whether a layer considers the annotation repeatable
     */
    private boolean isRepeatableInAnyLayer(Class<? extends Annotation> annotationClass, String annotation) {
        boolean registryChecked = false;
        for (AnnotationMetadata metadata : hierarchy) {
            if (metadata.getClass() == DefaultAnnotationMetadata.class) {
                if (!registryChecked) {
                    if (AnnotationMetadataSupport.getRepeatableAnnotation(annotation) != null) {
                        return true;
                    }
                    registryChecked = true;
                }
            } else if (metadata.isRepeatableAnnotation(annotationClass)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isRepeatableAnnotation(Class<? extends Annotation> annotation) {
        for (AnnotationMetadata metadata : hierarchy) {
            if (metadata.isRepeatableAnnotation(annotation)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isRepeatableAnnotation(String annotation) {
        for (AnnotationMetadata metadata : hierarchy) {
            if (metadata.isRepeatableAnnotation(annotation)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Optional<String> findRepeatableAnnotation(Class<? extends Annotation> annotation) {
        for (AnnotationMetadata metadata : hierarchy) {
            Optional<String> repeatable = metadata.findRepeatableAnnotation(annotation);
            if (repeatable.isPresent()) {
                return repeatable;
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<String> findRepeatableAnnotation(String annotation) {
        for (AnnotationMetadata metadata : hierarchy) {
            Optional<String> repeatable = metadata.findRepeatableAnnotation(annotation);
            if (repeatable.isPresent()) {
                return repeatable;
            }
        }
        return Optional.empty();
    }

    /**
     * Merges the hierarchy into one {@link MutableAnnotationMetadata}.
     *
     * @return merged metadata
     * @since 4.0.0
     */
    public MutableAnnotationMetadata merge() {
        MutableAnnotationMetadata newAnnotationMetadata = new MutableAnnotationMetadata();
        for (AnnotationMetadata annotationMetadata : hierarchy) {
            annotationMetadata = annotationMetadata.getTargetAnnotationMetadata();
            if (annotationMetadata.isEmpty()) {
                continue;
            }
            if (annotationMetadata instanceof AnnotationMetadataHierarchy annotationMetadataHierarchy) {
                newAnnotationMetadata.addAnnotationMetadata(annotationMetadataHierarchy.merge());
            } else if (annotationMetadata instanceof MutableAnnotationMetadata mutableAnnotationMetadata) {
                newAnnotationMetadata.addAnnotationMetadata(mutableAnnotationMetadata);
            } else if (annotationMetadata instanceof DefaultAnnotationMetadata defaultAnnotationMetadata) {
                newAnnotationMetadata.addAnnotationMetadata(defaultAnnotationMetadata);
            } else {
                throw new IllegalStateException("Unknown instance of AnnotationMetadata: " + annotationMetadata.getClass());
            }
        }
        return newAnnotationMetadata;
    }

    @Override
    public AnnotationMetadata copyAnnotationMetadata() {
        AnnotationMetadata[] copy = new AnnotationMetadata[hierarchy.length];
        System.arraycopy(hierarchy, 0, copy, 0, hierarchy.length);
        ArrayUtils.reverse(copy);
        return new AnnotationMetadataHierarchy(
            delegateDeclaredToAllElements,
            declaredMetadataOfAllElements,
            Arrays.stream(copy).map(AnnotationMetadata::copyAnnotationMetadata).toArray(AnnotationMetadata[]::new)
        );
    }

    /**
     * Creates a copy of this hierarchy with every element replaced by the result of the given mapper, which
     * allows the occurrence semantics of the hierarchy to be preserved by wrappers that need to map the
     * annotation values of each element.
     *
     * @param mapper The mapper applied to each element of the hierarchy
     * @return A new hierarchy of the mapped elements
     * @since 5.2.2
     */
    @Internal
    public AnnotationMetadataHierarchy mapLayers(Function<AnnotationMetadata, AnnotationMetadata> mapper) {
        AnnotationMetadata[] mapped = new AnnotationMetadata[hierarchy.length];
        for (int i = 0; i < hierarchy.length; i++) {
            mapped[i] = mapper.apply(hierarchy[i]);
        }
        // the constructor reverses the elements it is given
        ArrayUtils.reverse(mapped);
        return new AnnotationMetadataHierarchy(delegateDeclaredToAllElements, declaredMetadataOfAllElements, mapped);
    }

    /**
     * The size of the hierarchy.
     * @return The size
     * @since 4.0.0
     */
    public int size() {
        return hierarchy.length;
    }

    /**
     * The values of the layers in order, without duplicates. The list is created with the first value, sized for the
     * first layer with values, and the set to find duplicates only once there is a second value to compare.
     *
     * @param <E> The value type
     */
    private static final class UniqueValues<E> {
        private @Nullable List<E> list;
        private @Nullable Set<E> unique;

        void addAll(List<E> values) {
            int n = values.size();
            if (values instanceof RandomAccess) {
                // An index loop: the lists of the generated metadata are random access, and their iterators were
                // allocated on every call
                for (int i = 0; i < n; i++) {
                    add(values.get(i), n);
                }
            } else {
                for (E value : values) {
                    add(value, n);
                }
            }
        }

        private void add(E value, int layerSize) {
            if (list == null) {
                list = new ArrayList<>(layerSize);
                list.add(value);
                return;
            }
            if (unique == null) {
                // Few values are expected, so a small table
                unique = new HashSet<>(4);
                unique.add(list.get(0));
            }
            if (unique.add(value)) {
                list.add(value);
            }
        }

        boolean isEmpty() {
            return list == null;
        }

        List<E> list() {
            return list != null ? list : List.of();
        }
    }
}
