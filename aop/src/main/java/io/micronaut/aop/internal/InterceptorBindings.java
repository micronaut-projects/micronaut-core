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
package io.micronaut.aop.internal;

import io.micronaut.aop.InterceptorBinding;
import io.micronaut.aop.InterceptorKind;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Resolves the interceptor bindings of an element.
 *
 * @since 5.3.0
 */
@Internal
public final class InterceptorBindings {

    private InterceptorBindings() {
    }

    /**
     * Resolve interceptor binding for the given annotation metadata and kind.
     *
     * @param annotationMetadata The annotation metadata
     * @param kind The kind
     * @return The binding
     */
    public static Collection<AnnotationValue<?>> resolveInterceptorValues(AnnotationMetadata annotationMetadata, InterceptorKind kind) {
        annotationMetadata = annotationMetadata.getTargetAnnotationMetadata();
        if (annotationMetadata instanceof AnnotationMetadataHierarchy annotationMetadataHierarchy) {
            final List<AnnotationValue<InterceptorBinding>> declaredValues =
                annotationMetadataHierarchy.getDeclaredMetadata().getAnnotationValuesByType(InterceptorBinding.class);
            final List<AnnotationValue<InterceptorBinding>> parentValues =
                annotationMetadataHierarchy.getRootMetadata()
                    .getAnnotationValuesByType(InterceptorBinding.class);
            final int declaredSize = declaredValues.size();
            final int parentSize = parentValues.size();
            if (declaredSize == 0) {
                return parentSize == 0 ? Collections.emptyList() : resolveFlatBindings(parentValues, kind);
            }
            if (parentSize == 0) {
                return resolveFlatBindings(declaredValues, kind);
            }
            Set<AnnotationValue<?>> resolved = null;
            String singleDeclaredName = null;
            Set<String> declared = null;
            for (AnnotationValue<InterceptorBinding> declaredValue : declaredValues) {
                final String annotationName = declaredValue.stringValue().orElse(null);
                if (annotationName != null) {
                    final InterceptorKind specifiedKind = declaredValue.enumValue("kind", InterceptorKind.class).orElse(null);
                    if (specifiedKind == null || specifiedKind == kind) {
                        if (!annotationMetadata.isRepeatableAnnotation(annotationName)) {
                            if (declaredSize == 1) {
                                singleDeclaredName = annotationName;
                            } else {
                                if (declared == null) {
                                    declared = CollectionUtils.newHashSet(declaredSize);
                                }
                                declared.add(annotationName);
                            }
                        }
                        if (resolved == null) {
                            resolved = CollectionUtils.newHashSet(declaredSize + parentSize);
                        }
                        resolved.add(declaredValue);
                    }
                }
            }
            for (AnnotationValue<InterceptorBinding> parentValue : parentValues) {
                final String annotationName = parentValue.stringValue().orElse(null);
                if (annotationName != null
                    && !annotationName.equals(singleDeclaredName)
                    && (declared == null || !declared.contains(annotationName))) {
                    final InterceptorKind specifiedKind = parentValue.enumValue("kind", InterceptorKind.class).orElse(null);
                    if (specifiedKind == null || specifiedKind == kind) {
                        if (resolved == null) {
                            resolved = CollectionUtils.newHashSet(parentSize);
                        }
                        resolved.add(parentValue);
                    }
                }
            }

            return resolved != null ? resolved : Collections.emptyList();
        } else {
            return resolveFlatBindings(annotationMetadata.getAnnotationValuesByType(InterceptorBinding.class), kind);
        }
    }

    private static Collection<AnnotationValue<?>> resolveFlatBindings(List<AnnotationValue<InterceptorBinding>> bindings, InterceptorKind kind) {
        int size = bindings.size();
        if (size == 0) {
            return Collections.emptyList();
        }
        if (size == 1) {
            AnnotationValue<InterceptorBinding> av = bindings.get(0);
            if (av.stringValue().isPresent()) {
                InterceptorKind specifiedKind = av.enumValue("kind", InterceptorKind.class).orElse(null);
                if (specifiedKind == null || specifiedKind == kind) {
                    return List.of(av);
                }
            }
            return Collections.emptyList();
        }
        Set<AnnotationValue<?>> selectedBindings = null;
        for (AnnotationValue<InterceptorBinding> av : bindings) {
            if (av.stringValue().isEmpty()) {
                continue;
            }
            final InterceptorKind specifiedKind = av.enumValue("kind", InterceptorKind.class).orElse(null);
            if (specifiedKind == null || specifiedKind == kind) {
                if (selectedBindings == null) {
                    selectedBindings = CollectionUtils.newHashSet(size);
                }
                selectedBindings.add(av);
            }
        }
        return selectedBindings != null ? selectedBindings : Collections.emptyList();
    }
}
