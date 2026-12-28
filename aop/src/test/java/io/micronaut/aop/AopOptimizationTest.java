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
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanResolutionContext;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.qualifiers.InterceptorBindingQualifier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AopOptimizationTest {

    @Test
    void resolveInterceptorValuesFastPathsFlatAndHierarchy() {
        assertTrue(InterceptorBindings.resolveInterceptorValues(AnnotationMetadata.EMPTY_METADATA, InterceptorKind.AROUND).isEmpty());

        MutableAnnotationMetadata single = new MutableAnnotationMetadata();
        single.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of(
            "value", "com.example.AdviceA",
            "kind", InterceptorKind.AROUND,
            "bindMembers", true
        ));
        Collection<AnnotationValue<?>> matched = InterceptorBindings.resolveInterceptorValues(single, InterceptorKind.AROUND);
        assertEquals(1, matched.size());
        assertTrue(InterceptorBindings.resolveInterceptorValues(single, InterceptorKind.INTRODUCTION).isEmpty());

        MutableAnnotationMetadata parent = new MutableAnnotationMetadata();
        parent.addRepeatable(InterceptorBindingDefinitions.class.getName(),
            AnnotationValue.builder(InterceptorBinding.class).value("com.example.AdviceA").member("kind", InterceptorKind.AROUND).member("bindMembers", false).build());
        parent.addRepeatable(InterceptorBindingDefinitions.class.getName(),
            AnnotationValue.builder(InterceptorBinding.class).value("com.example.AdviceB").member("kind", InterceptorKind.AROUND).build());

        AnnotationMetadataHierarchy declaredOnly = new AnnotationMetadataHierarchy(AnnotationMetadata.EMPTY_METADATA, single);
        assertEquals(1, InterceptorBindings.resolveInterceptorValues(declaredOnly, InterceptorKind.AROUND).size());

        AnnotationMetadataHierarchy parentOnly = new AnnotationMetadataHierarchy(parent, AnnotationMetadata.EMPTY_METADATA);
        assertEquals(2, InterceptorBindings.resolveInterceptorValues(parentOnly, InterceptorKind.AROUND).size());

        // Single declared binding for AdviceA (bindMembers=true) overrides parent AdviceA (bindMembers=false), keeping parent AdviceB
        AnnotationMetadataHierarchy both = new AnnotationMetadataHierarchy(parent, single);
        Collection<AnnotationValue<?>> merged = InterceptorBindings.resolveInterceptorValues(both, InterceptorKind.AROUND);
        assertEquals(2, merged.size());
        AnnotationValue<?> mergedA = merged.stream()
            .filter(av -> "com.example.AdviceA".equals(av.stringValue().orElse(null)))
            .findFirst()
            .orElseThrow();
        assertTrue(mergedA.booleanValue("bindMembers").orElse(false));
        assertTrue(merged.stream().anyMatch(av -> "com.example.AdviceB".equals(av.stringValue().orElse(null))));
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

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void exactInterceptorBindingQualifierPreservesClassLoaderIdentityForResolvedTypes() throws Exception {
        String binaryName = DummyInterceptor.class.getName();
        String resourcePath = binaryName.replace('.', '/') + ".class";
        byte[] bytecode;
        try (InputStream is = DummyInterceptor.class.getClassLoader().getResourceAsStream(resourcePath)) {
            assertTrue(is != null);
            bytecode = is.readAllBytes();
        }
        ClassLoader isolatedLoader = new ClassLoader(DummyInterceptor.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (binaryName.equals(name)) {
                    Class<?> defined = defineClass(name, bytecode, 0, bytecode.length);
                    if (resolve) {
                        resolveClass(defined);
                    }
                    return defined;
                }
                return super.loadClass(name, resolve);
            }
        };
        Class<?> otherLoaderClass = isolatedLoader.loadClass(binaryName);
        Object otherLoaderInstance = otherLoaderClass.getDeclaredConstructor().newInstance();

        BeanType<Interceptor> otherLoaderBeanType = new BeanType<>() {
            @Override
            public Class<Interceptor> getBeanType() {
                return (Class<Interceptor>) otherLoaderClass;
            }

            @Override
            public AnnotationMetadata getAnnotationMetadata() {
                return AnnotationMetadata.EMPTY_METADATA;
            }

            @Override
            public boolean isEnabled(BeanContext context, @Nullable BeanResolutionContext resolutionContext) {
                return true;
            }
        };

        // Resolved class binding must not match a same-named class from another ClassLoader
        MutableAnnotationMetadata resolvedPoint = new MutableAnnotationMetadata();
        resolvedPoint.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of(
            "value", "com.example.AdviceA",
            "kind", InterceptorKind.AROUND,
            InterceptorBindingQualifier.META_MEMBER_INTERCEPTOR_TYPE, new AnnotationClassValue<>(DummyInterceptor.class)
        ));
        ExactInterceptorBindingQualifier<Interceptor> resolvedQualifier =
            ExactInterceptorBindingQualifier.of(resolvedPoint, InterceptorKind.AROUND);

        assertTrue(resolvedQualifier.matchesInterceptorType(new DummyInterceptor()));
        assertFalse(resolvedQualifier.matchesInterceptorType(otherLoaderInstance));
        assertFalse(resolvedQualifier.doesQualify(Interceptor.class, otherLoaderBeanType));

        // Unresolved class-name binding still falls back to name matching
        MutableAnnotationMetadata unresolvedPoint = new MutableAnnotationMetadata();
        unresolvedPoint.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of(
            "value", "com.example.AdviceA",
            "kind", InterceptorKind.AROUND,
            InterceptorBindingQualifier.META_MEMBER_INTERCEPTOR_TYPE, new AnnotationClassValue<>(binaryName)
        ));
        ExactInterceptorBindingQualifier<Interceptor> unresolvedQualifier =
            ExactInterceptorBindingQualifier.of(unresolvedPoint, InterceptorKind.AROUND);

        assertTrue(unresolvedQualifier.matchesInterceptorType(otherLoaderInstance));
        assertTrue(unresolvedQualifier.doesQualify(Interceptor.class, otherLoaderBeanType));

        // Resolved binding for the second ClassLoader's class
        MutableAnnotationMetadata otherResolvedPoint = new MutableAnnotationMetadata();
        otherResolvedPoint.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of(
            "value", "com.example.AdviceA",
            "kind", InterceptorKind.AROUND,
            InterceptorBindingQualifier.META_MEMBER_INTERCEPTOR_TYPE, new AnnotationClassValue<>(otherLoaderClass)
        ));
        ExactInterceptorBindingQualifier<Interceptor> otherResolvedQualifier =
            ExactInterceptorBindingQualifier.of(otherResolvedPoint, InterceptorKind.AROUND);

        // Single interception point binding BOTH same-named classes from different ClassLoaders retains both
        BeanType<Interceptor> primaryLoaderBeanType = new BeanType<>() {
            @Override
            public Class<Interceptor> getBeanType() {
                return (Class<Interceptor>) (Class<?>) DummyInterceptor.class;
            }

            @Override
            public AnnotationMetadata getAnnotationMetadata() {
                return AnnotationMetadata.EMPTY_METADATA;
            }

            @Override
            public boolean isEnabled(BeanContext context, @Nullable BeanResolutionContext resolutionContext) {
                return true;
            }
        };
        MutableAnnotationMetadata dualPoint = new MutableAnnotationMetadata();
        dualPoint.addRepeatable(InterceptorBindingDefinitions.class.getName(),
            new AnnotationValue<>(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of(
                "value", "com.example.AdviceA",
                "kind", InterceptorKind.AROUND,
                InterceptorBindingQualifier.META_MEMBER_INTERCEPTOR_TYPE, new AnnotationClassValue<>(DummyInterceptor.class)
            )));
        dualPoint.addRepeatable(InterceptorBindingDefinitions.class.getName(),
            new AnnotationValue<>(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of(
                "value", "com.example.AdviceB",
                "kind", InterceptorKind.AROUND,
                InterceptorBindingQualifier.META_MEMBER_INTERCEPTOR_TYPE, new AnnotationClassValue<>(otherLoaderClass)
            )));
        ExactInterceptorBindingQualifier<Interceptor> dualQualifier =
            ExactInterceptorBindingQualifier.of(dualPoint, InterceptorKind.AROUND);

        DummyInterceptor primaryInstance = new DummyInterceptor();
        assertTrue(dualQualifier.matchesInterceptorType(primaryInstance));
        assertTrue(dualQualifier.matchesInterceptorType(otherLoaderInstance));
        assertTrue(dualQualifier.doesQualify(Interceptor.class, primaryLoaderBeanType));
        assertTrue(dualQualifier.doesQualify(Interceptor.class, otherLoaderBeanType));

        // equals / hashCode and lookup-key isolation across resolved loaders and unresolved names
        assertEquals(resolvedQualifier, ExactInterceptorBindingQualifier.of(resolvedPoint, InterceptorKind.AROUND));
        assertEquals(resolvedQualifier.hashCode(), ExactInterceptorBindingQualifier.of(resolvedPoint, InterceptorKind.AROUND).hashCode());
        assertNotEquals(resolvedQualifier, unresolvedQualifier);
        assertNotEquals(resolvedQualifier, otherResolvedQualifier);
        assertNotEquals(otherResolvedQualifier, unresolvedQualifier);

        Map<ExactInterceptorBindingQualifier<Interceptor>, String> lookupMap = new HashMap<>();
        lookupMap.put(resolvedQualifier, "primary");
        lookupMap.put(otherResolvedQualifier, "other");
        lookupMap.put(unresolvedQualifier, "unresolved");
        assertEquals(3, lookupMap.size());
        assertEquals("primary", lookupMap.get(resolvedQualifier));
        assertEquals("other", lookupMap.get(otherResolvedQualifier));
        assertEquals("unresolved", lookupMap.get(unresolvedQualifier));

        try (ApplicationContext context = ApplicationContext.run()) {
            context.registerSingleton(primaryInstance);
            context.registerSingleton(otherLoaderInstance);

            Collection<Interceptor> primaryMatches = context.getBeansOfType(Interceptor.class, resolvedQualifier);
            assertEquals(1, primaryMatches.size());
            assertSame(primaryInstance, primaryMatches.iterator().next());

            Collection<Interceptor> otherMatches = context.getBeansOfType(Interceptor.class, otherResolvedQualifier);
            assertEquals(1, otherMatches.size());
            assertSame(otherLoaderInstance, otherMatches.iterator().next());

            Collection<Interceptor> unresolvedMatches = context.getBeansOfType(Interceptor.class, unresolvedQualifier);
            assertEquals(2, unresolvedMatches.size());
            assertTrue(unresolvedMatches.contains(primaryInstance));
            assertTrue(unresolvedMatches.contains(otherLoaderInstance));
        }
    }

    public static final class DummyInterceptor implements MethodInterceptor<Object, Object> {
        public DummyInterceptor() {
        }

        @Override
        public Object intercept(MethodInvocationContext<Object, Object> context) {
            return context.proceed();
        }
    }
}
