/*
 * Copyright 2017-2021 original authors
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
package io.micronaut.inject.qualifiers;

import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.ObjectUtils;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Qualifies interceptor beans by the {@code io.micronaut.aop.InterceptorBinding} annotations of an interception point.
 *
 * <p>A binding names the binding annotation and, when it binds members, the members are compared on the occurrences
 * of the binding annotation found on each side, see {@link #resolveBoundOccurrences(AnnotationValue, AnnotationMetadata)}.
 * An interceptor bound by name only applies wherever its binding annotation does.</p>
 *
 * @param <T> The bean type
 * @author graemerocher
 * @since 3.0.0
 */
@Internal
public final class InterceptorBindingQualifier<T> extends FilteringQualifier<T> {
    /**
     * The member of a binding written by earlier versions of the framework, carrying a copy of the occurrence of the
     * binding annotation the binding was declared through. Members are now compared on the occurrences themselves,
     * which a binding annotation retains, and the copy is only read where it is still present.
     */
    public static final String META_BINDING_VALUES = "$bindingValues";
    public static final String META_MEMBER_INTERCEPTOR_TYPE = "interceptorType";
    private static final String META_BIND_MEMBERS = "bindMembers";
    private static final String META_MATCH_ALL_OCCURRENCES = "matchAllOccurrences";
    /**
     * Sentinel stored in {@link #supportedAnnotationNames} when a binding matches by annotation name alone,
     * allowing {@link #doesQualify} to resolve presence and bound occurrences with a single map lookup.
     */
    private static final List<AnnotationValue<?>> MATCH_BY_NAME = List.of();
    private final Map<String, List<AnnotationValue<?>>> supportedAnnotationNames;
    private final Set<String> supportedInterceptorTypes;

    /**
     * Interceptor binding qualifiers.
     *
     * @param annotationMetadata The annotation metadata of the interception point, or of the parameter a proxy
     *                           receives its interceptors through
     */
    InterceptorBindingQualifier(AnnotationMetadata annotationMetadata) {
        Collection<AnnotationValue<Annotation>> annotationValues;
        AnnotationValue<Annotation> av = annotationMetadata.findAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING_QUALIFIER).orElse(null);
        if (av == null) {
            annotationValues = Collections.emptyList();
        } else {
            annotationValues = av.getAnnotations(AnnotationMetadata.VALUE_MEMBER);
        }
        if (annotationValues.isEmpty()) {
            annotationValues = annotationMetadata.getAnnotationValuesByName(AnnotationUtil.ANN_INTERCEPTOR_BINDING);
        }
        if (annotationValues.isEmpty()) {
            this.supportedAnnotationNames = Collections.emptyMap();
            this.supportedInterceptorTypes = Collections.emptySet();
            return;
        }
        this.supportedAnnotationNames = findSupportedAnnotations(annotationValues, annotationMetadata);
        Set<String> interceptorTypes = null;
        for (AnnotationValue<?> annotationValue : annotationValues) {
            AnnotationClassValue<?> classValue = annotationValue.annotationClassValue(META_MEMBER_INTERCEPTOR_TYPE).orElse(null);
            if (classValue != null) {
                if (interceptorTypes == null) {
                    interceptorTypes = CollectionUtils.newHashSet(annotationValues.size());
                }
                interceptorTypes.add(classValue.getName());
            }
        }
        this.supportedInterceptorTypes = interceptorTypes != null ? interceptorTypes : Collections.emptySet();
    }

    /**
     * Interceptor binding qualifiers.
     *
     * @param bindingAnnotations The binding annotations, compared by name
     */
    InterceptorBindingQualifier(Collection<AnnotationValue<Annotation>> bindingAnnotations) {
        if (CollectionUtils.isNotEmpty(bindingAnnotations)) {
            supportedAnnotationNames = findSupportedAnnotations(bindingAnnotations, null);
        } else {
            this.supportedAnnotationNames = Collections.emptyMap();
        }
        this.supportedInterceptorTypes = Collections.emptySet();
    }

    /**
     * Interceptor binding qualifiers of several interception points, which qualify an interceptor bound to any of them.
     *
     * <p>The occurrences of a binding annotation are resolved for each point in its own metadata, so that points
     * binding different members of the same annotation each keep theirs, and a point binding an annotation by name
     * qualifies every interceptor of it.</p>
     *
     * @param interceptionPoints The metadata of the interception points
     */
    private InterceptorBindingQualifier(AnnotationMetadata[] interceptionPoints) {
        final Map<String, List<AnnotationValue<?>>> annotationNames = new LinkedHashMap<>();
        Set<String> interceptorTypes = null;
        for (AnnotationMetadata interceptionPoint : interceptionPoints) {
            final Collection<AnnotationValue<Annotation>> annotationValues = interceptionPoint.getAnnotationValuesByName(AnnotationUtil.ANN_INTERCEPTOR_BINDING);
            if (annotationValues.isEmpty()) {
                continue;
            }
            for (Map.Entry<String, List<AnnotationValue<?>>> entry : findSupportedAnnotations(annotationValues, interceptionPoint).entrySet()) {
                String name = entry.getKey();
                List<AnnotationValue<?>> occurrences = entry.getValue();
                List<AnnotationValue<?>> merged = annotationNames.get(name);
                if (merged == null) {
                    annotationNames.put(name, occurrences == MATCH_BY_NAME ? MATCH_BY_NAME : new ArrayList<>(occurrences));
                } else if (merged != MATCH_BY_NAME) {
                    if (occurrences == MATCH_BY_NAME) {
                        annotationNames.put(name, MATCH_BY_NAME);
                    } else {
                        for (AnnotationValue<?> occurrence : occurrences) {
                            if (!merged.contains(occurrence)) {
                                merged.add(occurrence);
                            }
                        }
                    }
                }
            }
            for (AnnotationValue<?> annotationValue : annotationValues) {
                AnnotationClassValue<?> classValue = annotationValue.annotationClassValue(META_MEMBER_INTERCEPTOR_TYPE).orElse(null);
                if (classValue != null) {
                    if (interceptorTypes == null) {
                        interceptorTypes = new LinkedHashSet<>();
                    }
                    interceptorTypes.add(classValue.getName());
                }
            }
        }
        this.supportedAnnotationNames = annotationNames;
        this.supportedInterceptorTypes = interceptorTypes != null ? interceptorTypes : Collections.emptySet();
    }

    /**
     * Qualifies the interceptors bound to any of the given interception points, such as the methods of a proxy.
     * Merging the points into one metadata would keep a single occurrence of an annotation that does not repeat.
     *
     * @param interceptionPoints The metadata of the interception points
     * @param <T>                The bean type
     * @return The qualifier
     * @since 5.3.0
     */
    @Internal
    public static <T> InterceptorBindingQualifier<T> ofInterceptionPoints(AnnotationMetadata... interceptionPoints) {
        return new InterceptorBindingQualifier<>(interceptionPoints);
    }

    private static Map<String, List<AnnotationValue<?>>> findSupportedAnnotations(Collection<AnnotationValue<Annotation>> annotationValues,
                                                                                  @Nullable AnnotationMetadata annotationMetadata) {
        final Map<String, List<AnnotationValue<?>>> supportedAnnotationNames = CollectionUtils.newHashMap(annotationValues.size());
        for (AnnotationValue<?> annotationValue : annotationValues) {
            final String name = annotationValue.stringValue().orElse(null);
            if (name == null) {
                continue;
            }
            final List<AnnotationValue<?>> occurrences = resolveBoundOccurrences(annotationValue, annotationMetadata);
            if (occurrences != null) {
                List<AnnotationValue<?>> existing = supportedAnnotationNames.get(name);
                if (existing == null || existing == MATCH_BY_NAME) {
                    existing = new ArrayList<>(occurrences.size());
                    supportedAnnotationNames.put(name, existing);
                }
                existing.addAll(occurrences);
            } else {
                // an annotation carrying both @Around and @InterceptorBinding(bindMembers = true) records a
                // second binding which binds no members, and it must not discard the occurrences of the first
                supportedAnnotationNames.putIfAbsent(name, MATCH_BY_NAME);
            }
        }
        return supportedAnnotationNames;
    }

    @Override
    public boolean doesQualify(Class<T> beanType, BeanType<T> candidate) {
        if (!supportedInterceptorTypes.isEmpty() && supportedInterceptorTypes.contains(candidate.getBeanType().getName())) {
            return true;
        }
        if (supportedAnnotationNames.isEmpty()) {
            return false;
        }
        final AnnotationMetadata annotationMetadata = candidate.getAnnotationMetadata();
        List<AnnotationValue<Annotation>> interceptorValues = annotationMetadata.getAnnotationValuesByName(AnnotationUtil.ANN_INTERCEPTOR_BINDING);
        if (interceptorValues.isEmpty()) {
            return false;
        }
        for (AnnotationValue<?> interceptorBinding : interceptorValues) {
            final String annotationName = interceptorBinding.stringValue().orElse(null);
            if (annotationName == null) {
                continue;
            }
            final List<AnnotationValue<?>> bound = supportedAnnotationNames.get(annotationName);
            if (bound == null) {
                continue;
            }
            if (bound == MATCH_BY_NAME) {
                return true;
            }
            final List<AnnotationValue<?>> candidateOccurrences = resolveBoundOccurrences(interceptorBinding, annotationMetadata);
            if (candidateOccurrences == null || anyMatch(candidateOccurrences, bound)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The occurrences of the binding annotation a binding compares members with, in the given metadata.
     *
     * <p>{@code null} when the binding does not bind members, or when the metadata holds no occurrence of the
     * binding annotation: such a binding matches by name. Otherwise the occurrences of the binding annotation,
     * declared on the element or composed by another annotation and retained on it, with the members marked
     * {@code io.micronaut.context.annotation.NonBinding} left out. A binding written by an earlier version of the
     * framework carries a copy of its occurrence, which is used as is.</p>
     *
     * @param binding            The interceptor binding
     * @param annotationMetadata The metadata of the element the binding was declared on
     * @return The occurrences to compare, or {@code null} to compare by name
     * @since 5.2.0
     */
    @Internal
    @Nullable
    public static List<AnnotationValue<?>> resolveBoundOccurrences(AnnotationValue<?> binding,
                                                                   @Nullable AnnotationMetadata annotationMetadata) {
        return resolveBoundOccurrences(binding, annotationMetadata, false);
    }

    /**
     * The occurrences of the binding annotation a binding compares members with, in the given metadata.
     *
     * @param binding            The interceptor binding
     * @param annotationMetadata The metadata of the element the binding was declared on
     * @param declaredOverrides  Whether, for a hierarchy such as a method under its class, an occurrence declared
     *                           on the most specific element replaces the ones above it, the way the bindings
     *                           themselves are resolved for an interception point. A repeatable binding annotation
     *                           is resolved this way only when its binding sets {@code matchAllOccurrences}, which
     *                           also reads the occurrences from the metadata as compiled, without resolving
     *                           placeholders or evaluating expressions.
     * @return The occurrences to compare, or {@code null} to compare by name
     * @see #resolveBoundOccurrences(AnnotationValue, AnnotationMetadata)
     * @since 5.2.0
     */
    @Internal
    @Nullable
    public static List<AnnotationValue<?>> resolveBoundOccurrences(AnnotationValue<?> binding,
                                                                   @Nullable AnnotationMetadata annotationMetadata,
                                                                   boolean declaredOverrides) {
        return resolveOccurrences(binding, annotationMetadata, declaredOverrides, false);
    }

    /**
     * The occurrences of the binding annotation a binding compares members with, in the given metadata, as
     * {@link #resolveBoundOccurrences(AnnotationValue, AnnotationMetadata, boolean)} resolves them but with the
     * members marked {@code io.micronaut.context.annotation.NonBinding} kept, together with their
     * {@link AnnotationUtil#NON_BINDING_ATTRIBUTE} list. {@link AnnotationValue#matches(AnnotationValue)} leaves
     * them out, and also out of an occurrence on the other side which does not list them, such as one built at
     * runtime.
     *
     * @param binding            The interceptor binding
     * @param annotationMetadata The metadata of the element the binding was declared on
     * @param declaredOverrides  Whether an occurrence declared on the most specific element replaces the ones above it
     * @return The occurrences to compare, or {@code null} to compare by name
     * @since 5.3.0
     */
    @Internal
    @Nullable
    public static List<AnnotationValue<?>> resolveDeclaredOccurrences(AnnotationValue<?> binding,
                                                                      @Nullable AnnotationMetadata annotationMetadata,
                                                                      boolean declaredOverrides) {
        return resolveOccurrences(binding, annotationMetadata, declaredOverrides, true);
    }

    @Nullable
    private static List<AnnotationValue<?>> resolveOccurrences(AnnotationValue<?> binding,
                                                               @Nullable AnnotationMetadata annotationMetadata,
                                                               boolean declaredOverrides,
                                                               boolean keepNonBinding) {
        final AnnotationValue<?> copy = binding.getAnnotation(META_BINDING_VALUES).orElse(null);
        if (copy != null) {
            return List.of(copy);
        }
        final String annotationName = binding.stringValue().orElse(null);
        if (annotationName == null || annotationMetadata == null || !binding.booleanValue(META_BIND_MEMBERS).orElse(false)) {
            return null;
        }
        final boolean matchAllOccurrences = binding.booleanValue(META_MATCH_ALL_OCCURRENCES).orElse(false);
        // the metadata of a bean or method can be wrapped to resolve placeholders or evaluate expressions, and such
        // a wrapper hides the hierarchy of the element and does not know which annotations repeat: a binding
        // matching every occurrence reads the occurrences as compiled, on the interceptor and the interception point
        final AnnotationMetadata metadata = matchAllOccurrences
            ? annotationMetadata.getTargetAnnotationMetadata()
            : annotationMetadata;
        final Set<AnnotationValue<?>> occurrences = new LinkedHashSet<>(4);
        if (declaredOverrides
            && metadata instanceof AnnotationMetadataHierarchy hierarchy
            && (matchAllOccurrences || !metadata.isRepeatableAnnotation(annotationName))) {
            collectOccurrences(hierarchy.getDeclaredMetadata(), annotationName, keepNonBinding, occurrences);
            if (occurrences.isEmpty()) {
                collectOccurrences(hierarchy.getRootMetadata(), annotationName, keepNonBinding, occurrences);
            }
        } else {
            collectOccurrences(metadata, annotationName, keepNonBinding, occurrences);
        }
        return occurrences.isEmpty() ? null : new ArrayList<>(occurrences);
    }

    private static void collectOccurrences(AnnotationMetadata annotationMetadata,
                                           String annotationName,
                                           boolean keepNonBinding,
                                           Set<AnnotationValue<?>> occurrences) {
        if (annotationMetadata.isRepeatableAnnotation(annotationName)) {
            for (AnnotationValue<?> declared : annotationMetadata.getAnnotationValuesByName(annotationName)) {
                occurrences.add(boundMembers(declared, keepNonBinding));
            }
            collectRetained(annotationMetadata, annotationName, keepNonBinding, occurrences);
            return;
        }
        if (annotationMetadata.hasAnnotation(annotationName)) {
            annotationMetadata.findAnnotation(annotationName).ifPresent(declared -> occurrences.add(boundMembers(declared, keepNonBinding)));
        }
        int declared = occurrences.size();
        collectRetained(annotationMetadata, annotationName, keepNonBinding, occurrences);
        if (occurrences.size() == declared && !annotationMetadata.hasAnnotation(annotationName)) {
            // only composed, by annotations retaining nothing as compiled before the retained tree: the stereotype
            // the metadata flattens them into, which merges the members of every composing annotation, is all there is
            annotationMetadata.findAnnotation(annotationName).ifPresent(flattened -> occurrences.add(boundMembers(flattened, keepNonBinding)));
        }
    }

    private static void collectRetained(AnnotationMetadata annotationMetadata,
                                        String annotationName,
                                        boolean keepNonBinding,
                                        Set<AnnotationValue<?>> occurrences) {
        for (AnnotationValue<?> composing : annotationMetadata.getAnnotationValuesByStereotype(annotationName)) {
            collectRetained(composing, annotationName, keepNonBinding, occurrences);
        }
    }

    private static void collectRetained(AnnotationValue<?> composing,
                                        String annotationName,
                                        boolean keepNonBinding,
                                        Set<AnnotationValue<?>> occurrences) {
        final List<AnnotationValue<?>> stereotypes = composing.getStereotypes();
        if (stereotypes == null) {
            return;
        }
        for (AnnotationValue<?> stereotype : stereotypes) {
            if (annotationName.equals(stereotype.getAnnotationName())) {
                occurrences.add(boundMembers(stereotype, keepNonBinding));
            } else {
                collectRetained(stereotype, annotationName, keepNonBinding, occurrences);
            }
        }
    }

    private static AnnotationValue<?> boundMembers(AnnotationValue<?> occurrence, boolean keepNonBinding) {
        if (keepNonBinding) {
            return occurrence;
        }
        final String[] nonBinding = occurrence.stringValues(AnnotationUtil.NON_BINDING_ATTRIBUTE);
        if (nonBinding.length == 0) {
            return occurrence;
        }
        final Map<CharSequence, Object> members = new LinkedHashMap<>(occurrence.getValues());
        for (String member : nonBinding) {
            members.remove(member);
        }
        members.remove(AnnotationUtil.NON_BINDING_ATTRIBUTE);
        return new AnnotationValue<>(occurrence.getAnnotationName(), members, occurrence.getDefaultValues());
    }

    /**
     * Whether any occurrence of one side is the same annotation as any occurrence of the other, every member
     * compared with the defaults filled in.
     *
     * @param occurrences      The occurrences of one side
     * @param otherOccurrences The occurrences of the other side
     * @return Whether one pair matches
     * @since 5.2.0
     */
    @Internal
    public static boolean anyMatch(Collection<AnnotationValue<?>> occurrences, Collection<AnnotationValue<?>> otherOccurrences) {
        for (AnnotationValue<?> occurrence : occurrences) {
            for (AnnotationValue<?> other : otherOccurrences) {
                if (occurrence.matches(other)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether two binding occurrences are the same annotation.
     *
     * @param interceptorValues    The occurrence bound on the interceptor
     * @param interceptPointValues The occurrence at the interception point
     * @return Whether the two are the same annotation, or there is nothing bound on the interceptor
     */
    @Internal
    public static boolean bindingValuesMatch(@Nullable AnnotationValue<?> interceptorValues,
                                             @Nullable AnnotationValue<?> interceptPointValues) {
        if (interceptorValues == null) {
            return true;
        }
        return interceptorValues.matches(interceptPointValues);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        InterceptorBindingQualifier<?> that = (InterceptorBindingQualifier<?>) o;
        return supportedAnnotationNames.equals(that.supportedAnnotationNames) && supportedInterceptorTypes.equals(that.supportedInterceptorTypes);
    }

    @Override
    public int hashCode() {
        return ObjectUtils.hash(supportedAnnotationNames, supportedInterceptorTypes);
    }

    @Override
    public String toString() {
        if (CollectionUtils.isEmpty(supportedAnnotationNames) && CollectionUtils.isEmpty(supportedInterceptorTypes)) {
            return "@InterceptorBinding(NONE)";
        } else {
            return supportedAnnotationNames.keySet().stream().map((name) -> "@InterceptorBinding(" + NameUtils.getShortenedName(name) + ")").collect(Collectors.joining(" ")) +
                    supportedInterceptorTypes.stream().map((type) -> "@InterceptorBinding(interceptorType = " + NameUtils.getShortenedName(type) + ")").collect(Collectors.joining(" "));
        }
    }
}
