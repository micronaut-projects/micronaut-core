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
package io.micronaut.aop;

import io.micronaut.aop.internal.InterceptorBindings;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.ObjectUtils;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.qualifiers.FilteringQualifier;
import io.micronaut.inject.qualifiers.InterceptorBindingQualifier;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Qualifies beans by their interceptor bindings the way the interceptor registry selects the interceptors of an
 * interception point, for beans of any type.
 *
 * <p>A candidate qualifies when it declares at least one interceptor binding of the given kind and every one of
 * them applies at the interception point, which may bind more:</p>
 *
 * <ul>
 *     <li>a binding which does not bind members applies wherever the point has its binding annotation;</li>
 *     <li>a binding with {@link InterceptorBinding#bindMembers()} applies when one of the occurrences of the
 *     binding annotation on the candidate is the same annotation as one at the point, compared with
 *     {@link AnnotationValue#matches(AnnotationValue)};</li>
 *     <li>a binding which also sets {@link InterceptorBinding#matchAllOccurrences()} requires every occurrence on the
 *     candidate to be the same annotation as one at the point, with the occurrences declared on a method replacing
 *     those of its class.</li>
 * </ul>
 *
 * <p>Members marked {@link io.micronaut.context.annotation.NonBinding} take no part. An occurrence built at runtime
 * does not list them, and the members the other side lists are left out of it as well.</p>
 *
 * <p>A candidate which does not declare its bindings through {@link InterceptorBinding} can be given by the
 * occurrences of its binding annotations, see {@link #matches(Collection)}.</p>
 *
 * <p>The bean-candidate pre-filter {@link io.micronaut.inject.qualifiers.Qualifiers#byInterceptorBinding} instead
 * accepts a candidate any of whose bindings applies.</p>
 *
 * @param <T> The bean type
 * @since 5.3.0
 */
@Experimental
public final class ExactInterceptorBindingQualifier<T> extends FilteringQualifier<T> {

    private final InterceptorKind kind;
    /**
     * Per binding annotation, the occurrences of each binding of the point; an empty list for a binding which
     * binds no members.
     */
    private final Map<String, List<List<AnnotationValue<?>>>> pointOccurrences;
    private final Set<String> interceptorTypes;
    /**
     * The interceptor types which resolve to a class, a bean of a subtype of which qualifies as well.
     */
    private final List<Class<?>> interceptorClasses;
    /**
     * The interceptor type names whose {@link AnnotationClassValue} has no resolved class.
     */
    private final Set<String> unresolvedInterceptorTypes;

    private ExactInterceptorBindingQualifier(InterceptorKind kind,
                                             Map<String, List<List<AnnotationValue<?>>>> pointOccurrences,
                                             @Nullable Map<String, @Nullable Class<?>> interceptorTypes) {
        this.kind = kind;
        this.pointOccurrences = pointOccurrences;
        if (interceptorTypes == null || interceptorTypes.isEmpty()) {
            this.interceptorTypes = Collections.emptySet();
            this.interceptorClasses = Collections.emptyList();
            this.unresolvedInterceptorTypes = Collections.emptySet();
        } else {
            this.interceptorTypes = interceptorTypes.keySet();
            List<Class<?>> classes = null;
            Set<String> unresolved = null;
            for (Map.Entry<String, @Nullable Class<?>> entry : interceptorTypes.entrySet()) {
                Class<?> type = entry.getValue();
                if (type != null) {
                    if (classes == null) {
                        classes = new ArrayList<>(interceptorTypes.size());
                    }
                    classes.add(type);
                } else {
                    if (unresolved == null) {
                        unresolved = new LinkedHashSet<>(2);
                    }
                    unresolved.add(entry.getKey());
                }
            }
            this.interceptorClasses = classes != null ? classes : Collections.emptyList();
            this.unresolvedInterceptorTypes = unresolved != null ? unresolved : Collections.emptySet();
        }
    }

    /**
     * Qualifies the beans bound to an interception point.
     *
     * <p>The occurrences of a binding annotation declared on a method replace those of its class, as the
     * bindings themselves do. A point bound to an interceptor type, through {@code @Type} on its binding
     * annotation, also qualifies a bean of that type or of a subtype of it.</p>
     *
     * @param interceptionPoint The metadata of the interception point, such as an executable method
     * @param kind              The kind of the bindings to compare
     * @param <T>               The bean type
     * @return The qualifier
     */
    public static <T> ExactInterceptorBindingQualifier<T> of(AnnotationMetadata interceptionPoint, InterceptorKind kind) {
        return of(interceptionPoint, kind, InterceptorBindings.resolveInterceptorValues(interceptionPoint, kind));
    }

    /**
     * Qualifies the beans bound to an interception point using pre-resolved interceptor bindings.
     *
     * @param interceptionPoint The metadata of the interception point
     * @param kind              The kind of the bindings to compare
     * @param resolvedBindings  The bindings already resolved via {@link InterceptorBindings#resolveInterceptorValues}
     * @param <T>               The bean type
     * @return The qualifier
     */
    @Internal
    public static <T> ExactInterceptorBindingQualifier<T> of(AnnotationMetadata interceptionPoint,
                                                             InterceptorKind kind,
                                                             Collection<AnnotationValue<?>> resolvedBindings) {
        if (resolvedBindings.isEmpty()) {
            return new ExactInterceptorBindingQualifier<>(kind, Collections.emptyMap(), null);
        }
        Map<String, List<List<AnnotationValue<?>>>> occurrences = LinkedHashMap.newLinkedHashMap(resolvedBindings.size());
        Map<String, @Nullable Class<?>> interceptorTypes = null;
        for (AnnotationValue<?> binding : resolvedBindings) {
            AnnotationClassValue<?> typeValue = binding.annotationClassValue(InterceptorBindingQualifier.META_MEMBER_INTERCEPTOR_TYPE).orElse(null);
            if (typeValue != null) {
                if (interceptorTypes == null) {
                    interceptorTypes = new LinkedHashMap<>();
                }
                interceptorTypes.put(typeValue.getName(), typeValue.getType().orElse(null));
            }
            String annotationName = binding.stringValue().orElse(null);
            if (annotationName == null) {
                continue;
            }
            List<AnnotationValue<?>> bound =
                InterceptorBindingQualifier.resolveDeclaredOccurrences(binding, interceptionPoint, true);
            occurrences.computeIfAbsent(annotationName, k -> new ArrayList<>(2))
                .add(bound != null ? bound : List.of());
        }
        return new ExactInterceptorBindingQualifier<>(kind, occurrences, interceptorTypes);
    }

    /**
     * Qualifies the beans bound to an interception point given by the occurrences of its binding annotations, such
     * as the annotations of a programmatic lookup.
     *
     * <p>Each value is an occurrence of a binding annotation, repeatable annotations given one value per
     * occurrence. The binding annotations an occurrence composes and retains, read through
     * {@link AnnotationValue#getStereotypes()}, are bindings of the point as well, as they are for a point read from
     * metadata. A value built without the defaults of its annotation takes those of the occurrence it is compared
     * with, so it may leave a defaulted member out.</p>
     *
     * @param occurrences The occurrences of the binding annotations of the point
     * @param kind        The kind of the bindings to compare
     * @param <T>         The bean type
     * @return The qualifier
     */
    public static <T> ExactInterceptorBindingQualifier<T> ofOccurrences(Collection<? extends AnnotationValue<?>> occurrences,
                                                                         InterceptorKind kind) {
        Map<String, List<AnnotationValue<?>>> grouped = group(occurrences);
        Map<String, List<List<AnnotationValue<?>>>> pointOccurrences = LinkedHashMap.newLinkedHashMap(grouped.size());
        grouped.forEach((name, group) -> pointOccurrences.put(name, List.of(group)));
        return new ExactInterceptorBindingQualifier<>(kind, pointOccurrences, Map.of());
    }

    @Override
    public boolean doesQualify(Class<T> beanType, BeanType<T> candidate) {
        Class<T> candidateType = candidate.getBeanType();
        for (Class<?> interceptorClass : interceptorClasses) {
            if (interceptorClass.isAssignableFrom(candidateType)) {
                return true;
            }
        }
        if (!unresolvedInterceptorTypes.isEmpty() && unresolvedInterceptorTypes.contains(candidateType.getName())) {
            return true;
        }
        return matches(candidate.getAnnotationMetadata());
    }

    /**
     * Whether the given bean instance matches any explicit {@code interceptorType} binding on this point.
     *
     * @param bean The interceptor instance
     * @return Whether the bean matches an explicit interceptor type binding
     */
    @Internal
    public boolean matchesInterceptorType(Object bean) {
        if (interceptorTypes.isEmpty()) {
            return false;
        }
        for (Class<?> interceptorClass : interceptorClasses) {
            if (interceptorClass.isInstance(bean)) {
                return true;
            }
        }
        return !unresolvedInterceptorTypes.isEmpty() && unresolvedInterceptorTypes.contains(bean.getClass().getName());
    }

    /**
     * Whether a candidate is bound to the interception point: it declares at least one interceptor binding of the
     * kind of this qualifier, and every one of them applies at the point.
     *
     * @param candidateMetadata The annotation metadata of the candidate, such as an interceptor bean definition
     * @return Whether the candidate is bound to the point
     */
    public boolean matches(AnnotationMetadata candidateMetadata) {
        if (pointOccurrences.isEmpty()) {
            return false;
        }
        AnnotationMetadata targetMetadata = candidateMetadata.getTargetAnnotationMetadata();
        if (targetMetadata instanceof AnnotationMetadataHierarchy) {
            return matchesBindings(candidateMetadata, InterceptorBindings.resolveInterceptorValues(candidateMetadata, kind));
        }
        List<AnnotationValue<InterceptorBinding>> bindings = targetMetadata.getAnnotationValuesByType(InterceptorBinding.class);
        if (bindings.isEmpty()) {
            return false;
        }
        boolean bound = false;
        for (AnnotationValue<InterceptorBinding> binding : bindings) {
            String annotationName = bindingNameOfKind(binding);
            if (annotationName != null) {
                bound = true;
                List<List<AnnotationValue<?>>> point = pointOccurrences.get(annotationName);
                if (point == null) {
                    return false;
                }
                List<AnnotationValue<?>> candidateOccurrences =
                    InterceptorBindingQualifier.resolveDeclaredOccurrences(binding, candidateMetadata, false);
                if (candidateOccurrences != null
                    && !applies(point, candidateOccurrences, binding.booleanValue(InterceptorBinding.META_MATCH_ALL_OCCURRENCES).orElse(false))) {
                    return false;
                }
            }
        }
        return bound;
    }

    /**
     * The name of the annotation a binding binds, when the binding is of the kind of this qualifier.
     *
     * @param binding The binding
     * @return The annotation name or {@code null} if the binding names no annotation or is of another kind
     */
    private @Nullable String bindingNameOfKind(AnnotationValue<InterceptorBinding> binding) {
        String annotationName = binding.stringValue().orElse(null);
        if (annotationName == null) {
            return null;
        }
        InterceptorKind specifiedKind = binding.enumValue("kind", InterceptorKind.class).orElse(null);
        return specifiedKind != null && specifiedKind != kind ? null : annotationName;
    }

    private boolean matchesBindings(AnnotationMetadata candidateMetadata, Collection<AnnotationValue<?>> bindings) {
        boolean bound = false;
        for (AnnotationValue<?> binding : bindings) {
            String annotationName = binding.stringValue().orElse(null);
            if (annotationName == null) {
                continue;
            }
            bound = true;
            List<List<AnnotationValue<?>>> point = pointOccurrences.get(annotationName);
            if (point == null) {
                return false;
            }
            List<AnnotationValue<?>> candidateOccurrences =
                InterceptorBindingQualifier.resolveDeclaredOccurrences(binding, candidateMetadata, false);
            if (candidateOccurrences != null
                && !applies(point, candidateOccurrences, binding.booleanValue(InterceptorBinding.META_MATCH_ALL_OCCURRENCES).orElse(false))) {
                return false;
            }
        }
        return bound;
    }

    /**
     * Whether a candidate given by the occurrences of its binding annotations is bound to the interception point,
     * for a candidate which does not declare its bindings through {@link InterceptorBinding}, such as an
     * interceptor class of another programming model which records its binding annotations itself.
     *
     * <p>The occurrences are grouped by annotation, and each group is compared as a binding with
     * {@link InterceptorBinding#bindMembers()} and {@link InterceptorBinding#matchAllOccurrences()}: the point must
     * have the binding annotation, and every occurrence of the group must be the same annotation as one at the
     * point, which may declare more. A binding the point has without binding members applies by name. Each value
     * is an occurrence of a binding annotation, repeatable annotations given one value per occurrence, and the
     * binding annotations an occurrence retains are bindings of the candidate as well.</p>
     *
     * @param candidateOccurrences The occurrences of the binding annotations of the candidate
     * @return Whether the candidate has at least one occurrence and every one of them applies at the point
     */
    public boolean matches(Collection<? extends AnnotationValue<?>> candidateOccurrences) {
        if (candidateOccurrences.isEmpty() || pointOccurrences.isEmpty()) {
            return false;
        }
        Map<String, List<AnnotationValue<?>>> grouped = group(candidateOccurrences);
        for (Map.Entry<String, List<AnnotationValue<?>>> group : grouped.entrySet()) {
            List<List<AnnotationValue<?>>> point = pointOccurrences.get(group.getKey());
            if (point == null || !applies(point, group.getValue(), true)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The occurrences grouped by annotation, each followed by the occurrences it retains, as the retained tree is
     * how an occurrence carries the binding annotations it composes.
     */
    private static Map<String, List<AnnotationValue<?>>> group(Collection<? extends AnnotationValue<?>> occurrences) {
        Map<String, List<AnnotationValue<?>>> grouped = new LinkedHashMap<>();
        for (AnnotationValue<?> occurrence : occurrences) {
            add(occurrence, grouped);
        }
        return grouped;
    }

    private static void add(AnnotationValue<?> occurrence, Map<String, List<AnnotationValue<?>>> grouped) {
        grouped.computeIfAbsent(occurrence.getAnnotationName(), k -> new ArrayList<>(2)).add(occurrence);
        List<AnnotationValue<?>> retained = occurrence.getStereotypes();
        if (retained == null) {
            return;
        }
        for (AnnotationValue<?> composed : retained) {
            // a binding annotation retains the meta-annotation marking it as one, which binds nothing itself
            if (!AnnotationUtil.ANN_INTERCEPTOR_BINDING.equals(composed.getAnnotationName())) {
                add(composed, grouped);
            }
        }
    }

    /**
     * Whether the occurrences of a binding annotation on the candidate apply at the point, which has the annotation.
     */
    private static boolean applies(List<List<AnnotationValue<?>>> point, List<AnnotationValue<?>> candidateOccurrences, boolean matchAllOccurrences) {
        boolean boundByOccurrences = false;
        boolean boundByNoOccurrences = false;
        for (List<AnnotationValue<?>> occurrences : point) {
            if (occurrences.isEmpty()) {
                // an annotation carrying both @Around and @InterceptorBinding(bindMembers = true) records a
                // second binding which binds no members, and it must not decide the match while a binding
                // carrying the occurrences the point binds by is present
                boundByNoOccurrences = true;
                continue;
            }
            boundByOccurrences = true;
            if (matchAllOccurrences
                ? allMatch(candidateOccurrences, occurrences)
                : InterceptorBindingQualifier.anyMatch(candidateOccurrences, occurrences)) {
                return true;
            }
        }
        // a point binding no members at all is one compiled before the candidate bound by them
        return boundByNoOccurrences && !boundByOccurrences;
    }

    /**
     * Whether every occurrence declared on the candidate is the same annotation as one of the occurrences at the
     * point, which may declare more.
     */
    private static boolean allMatch(List<AnnotationValue<?>> candidateOccurrences,
                                    List<AnnotationValue<?>> pointOccurrences) {
        for (AnnotationValue<?> required : candidateOccurrences) {
            boolean found = false;
            for (AnnotationValue<?> present : pointOccurrences) {
                if (required.matches(present)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean equals(@Nullable Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        ExactInterceptorBindingQualifier<?> that = (ExactInterceptorBindingQualifier<?>) o;
        return kind == that.kind && interceptorTypes.equals(that.interceptorTypes) && samePoint(pointOccurrences, that.pointOccurrences);
    }

    /**
     * Whether two points hold the same occurrences, every member compared. {@link AnnotationValue#equals(Object)}
     * passes over a member one side does not declare, and two qualifiers equal that way would share the beans a
     * lookup caches for either.
     */
    private static boolean samePoint(Map<String, List<List<AnnotationValue<?>>>> point,
                                     Map<String, List<List<AnnotationValue<?>>>> otherPoint) {
        if (!point.keySet().equals(otherPoint.keySet())) {
            return false;
        }
        for (Map.Entry<String, List<List<AnnotationValue<?>>>> entry : point.entrySet()) {
            List<List<AnnotationValue<?>>> bindings = entry.getValue();
            List<List<AnnotationValue<?>>> otherBindings = otherPoint.get(entry.getKey());
            if (otherBindings == null || bindings.size() != otherBindings.size()) {
                return false;
            }
            for (int i = 0; i < bindings.size(); i++) {
                if (!sameValue(bindings.get(i), otherBindings.get(i))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean sameValue(@Nullable Object value, @Nullable Object otherValue) {
        if (value == null || otherValue == null) {
            return value == otherValue;
        }
        if (value instanceof AnnotationValue<?> occurrence) {
            return otherValue instanceof AnnotationValue<?> other
                && occurrence.getAnnotationName().equals(other.getAnnotationName())
                && sameMembers(occurrence.getValues(), other.getValues())
                && sameMembers(nonNull(occurrence.getDefaultValues()), nonNull(other.getDefaultValues()));
        }
        if (value instanceof Object[] array) {
            return otherValue instanceof Object[] otherArray && sameElements(Arrays.asList(array), Arrays.asList(otherArray));
        }
        if (value instanceof List<?> list) {
            return otherValue instanceof List<?> otherList && sameElements(list, otherList);
        }
        return !(otherValue instanceof AnnotationValue<?>) && AnnotationUtil.areEqual(value, otherValue);
    }

    private static boolean sameElements(List<?> elements, List<?> otherElements) {
        if (elements.size() != otherElements.size()) {
            return false;
        }
        for (int i = 0; i < elements.size(); i++) {
            if (!sameValue(elements.get(i), otherElements.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameMembers(Map<CharSequence, Object> members, Map<CharSequence, Object> otherMembers) {
        if (members.size() != otherMembers.size()) {
            return false;
        }
        for (Map.Entry<CharSequence, Object> member : members.entrySet()) {
            if (!otherMembers.containsKey(member.getKey()) || !sameValue(member.getValue(), otherMembers.get(member.getKey()))) {
                return false;
            }
        }
        return true;
    }

    private static Map<CharSequence, Object> nonNull(@Nullable Map<CharSequence, Object> members) {
        return members != null ? members : Map.of();
    }

    @Override
    public int hashCode() {
        return ObjectUtils.hash(kind, pointOccurrences, interceptorTypes);
    }

    @Override
    public String toString() {
        return pointOccurrences.keySet().stream()
            .map(name -> "@InterceptorBinding(" + NameUtils.getShortenedName(name) + ", exact)")
            .collect(Collectors.joining(" "))
            + interceptorTypes.stream()
            .map(type -> " @InterceptorBinding(interceptorType = " + NameUtils.getShortenedName(type) + ")")
            .collect(Collectors.joining());
    }
}
