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
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.qualifiers.InterceptorBindingQualifier;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AopOptimizationTest {

    @Test
    void resolveInterceptorValuesFastPathsFlatAndHierarchy() {
        assertTrue(InterceptorBindings.resolveInterceptorValues(AnnotationMetadata.EMPTY_METADATA, InterceptorKind.AROUND).isEmpty());

        MutableAnnotationMetadata single = new MutableAnnotationMetadata();
        single.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of("value", "com.example.AdviceA", "kind", InterceptorKind.AROUND));
        Collection<AnnotationValue<?>> matched = InterceptorBindings.resolveInterceptorValues(single, InterceptorKind.AROUND);
        assertEquals(1, matched.size());
        assertTrue(InterceptorBindings.resolveInterceptorValues(single, InterceptorKind.INTRODUCTION).isEmpty());

        MutableAnnotationMetadata parent = new MutableAnnotationMetadata();
        parent.addRepeatable(InterceptorBindingDefinitions.class.getName(),
            AnnotationValue.builder(InterceptorBinding.class).value("com.example.AdviceA").member("kind", InterceptorKind.AROUND).build());
        parent.addRepeatable(InterceptorBindingDefinitions.class.getName(),
            AnnotationValue.builder(InterceptorBinding.class).value("com.example.AdviceB").member("kind", InterceptorKind.AROUND).build());

        AnnotationMetadataHierarchy declaredOnly = new AnnotationMetadataHierarchy(AnnotationMetadata.EMPTY_METADATA, single);
        assertEquals(1, InterceptorBindings.resolveInterceptorValues(declaredOnly, InterceptorKind.AROUND).size());

        AnnotationMetadataHierarchy parentOnly = new AnnotationMetadataHierarchy(parent, AnnotationMetadata.EMPTY_METADATA);
        assertEquals(2, InterceptorBindings.resolveInterceptorValues(parentOnly, InterceptorKind.AROUND).size());

        // Single declared binding for AdviceA overrides parent AdviceA, keeping parent AdviceB
        AnnotationMetadataHierarchy both = new AnnotationMetadataHierarchy(parent, single);
        Collection<AnnotationValue<?>> merged = InterceptorBindings.resolveInterceptorValues(both, InterceptorKind.AROUND);
        assertEquals(2, merged.size());
    }

    @Test
    void exactInterceptorBindingQualifierPreResolvedAndFlatMatches() {
        MutableAnnotationMetadata pointMeta = new MutableAnnotationMetadata();
        pointMeta.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of(
            "value", "com.example.AdviceA",
            "kind", InterceptorKind.AROUND,
            InterceptorBindingQualifier.META_MEMBER_INTERCEPTOR_TYPE, new AnnotationClassValue<>(DummyInterceptor.class)
        ));
        Collection<AnnotationValue<?>> resolved = InterceptorBindings.resolveInterceptorValues(pointMeta, InterceptorKind.AROUND);
        ExactInterceptorBindingQualifier<Interceptor<?, ?>> qualifier = ExactInterceptorBindingQualifier.of(pointMeta, InterceptorKind.AROUND, resolved);

        assertTrue(qualifier.matchesInterceptorType(new DummyInterceptor()));
        assertFalse(qualifier.matchesInterceptorType("not-an-interceptor"));

        MutableAnnotationMetadata matchingCandidate = new MutableAnnotationMetadata();
        matchingCandidate.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of("value", "com.example.AdviceA", "kind", InterceptorKind.AROUND));
        assertTrue(qualifier.matches(matchingCandidate));

        MutableAnnotationMetadata wrongKindCandidate = new MutableAnnotationMetadata();
        wrongKindCandidate.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of("value", "com.example.AdviceA", "kind", InterceptorKind.INTRODUCTION));
        assertFalse(qualifier.matches(wrongKindCandidate));

        MutableAnnotationMetadata wrongNameCandidate = new MutableAnnotationMetadata();
        wrongNameCandidate.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of("value", "com.example.Other", "kind", InterceptorKind.AROUND));
        assertFalse(qualifier.matches(wrongNameCandidate));

        ExactInterceptorBindingQualifier<Interceptor<?, ?>> emptyQualifier = ExactInterceptorBindingQualifier.of(AnnotationMetadata.EMPTY_METADATA, InterceptorKind.AROUND);
        assertFalse(emptyQualifier.matches(matchingCandidate));
        assertFalse(emptyQualifier.matchesInterceptorType(new DummyInterceptor()));
    }

    private static final class DummyInterceptor implements MethodInterceptor<Object, Object> {
        @Override
        public Object intercept(MethodInvocationContext<Object, Object> context) {
            return context.proceed();
        }
    }
}
