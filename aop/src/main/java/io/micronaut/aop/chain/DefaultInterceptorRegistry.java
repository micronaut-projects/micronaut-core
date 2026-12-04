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
package io.micronaut.aop.chain;

import io.micronaut.aop.Adapter;
import io.micronaut.aop.ExactInterceptorBindingQualifier;
import io.micronaut.aop.ConstructorInterceptor;
import io.micronaut.aop.Interceptor;
import io.micronaut.aop.InterceptorKind;
import io.micronaut.aop.InterceptorRegistry;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanContextConfigurable;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.EnvironmentConfigurable;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.BeanConstructor;
import io.micronaut.core.naming.Described;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.Executable;
import io.micronaut.inject.ExecutableMethod;
import org.jspecify.annotations.NullMarked;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Default implementation of the interceptor registry interface.
 *
 * @author graemerocher
 * @since 3.0.0
 */
@Internal
@NullMarked
public final class DefaultInterceptorRegistry implements InterceptorRegistry {
    private static final Logger LOG = LoggerFactory.getLogger(InterceptorChain.class);
    private static final MethodInterceptor<?, ?>[] ZERO_METHOD_INTERCEPTORS = new MethodInterceptor[0];
    private static final Interceptor[] ZERO_INTERCEPTORS = new Interceptor[0];
    private final BeanContext beanContext;

    public DefaultInterceptorRegistry(BeanContext beanContext) {
        this.beanContext = beanContext;
    }

    @Override
    public <T> Interceptor<T, ?>[] resolveInterceptors(
        Executable<T, ?> method,
        Collection<BeanRegistration<Interceptor<T, ?>>> interceptors,
        InterceptorKind interceptorKind) {
        final AnnotationMetadata annotationMetadata = method.getAnnotationMetadata();
        if (interceptors.isEmpty()) {
            return resolveToNone((ExecutableMethod<?, ?>) method, interceptorKind, annotationMetadata);
        }
        instrumentAnnotationMetadata(beanContext, method);
        final Collection<AnnotationValue<?>> applicableBindings
            = AbstractInterceptorChain.resolveInterceptorValues(
            annotationMetadata,
            interceptorKind
        );
        if (applicableBindings.isEmpty()) {
            return resolveToNone((ExecutableMethod<?, ?>) method, interceptorKind, annotationMetadata);
        }
        final Interceptor<T, ?>[] resolvedInterceptors = findInterceptors(
            method.getDeclaringType(),
            interceptors,
            ExactInterceptorBindingQualifier.of(annotationMetadata, interceptorKind, applicableBindings),
            true,
            false
        );
        if (LOG.isTraceEnabled()) {
            LOG.trace("Resolved {} {} interceptors out of a possible {} for method: {} - {}", resolvedInterceptors.length, interceptorKind, interceptors.size(), method.getDeclaringType(), method instanceof Described d ? d.getDescription(true) : method.toString());
            for (int i = 0; i < resolvedInterceptors.length; i++) {
                Interceptor<?, ?> resolvedInterceptor = resolvedInterceptors[i];
                LOG.trace("Interceptor {} - {}", i, resolvedInterceptor);
            }
        }
        return resolvedInterceptors;
    }

    @SuppressWarnings("rawtypes")
    private Interceptor[] resolveToNone(ExecutableMethod<?, ?> method,
                                        InterceptorKind interceptorKind,
                                        AnnotationMetadata annotationMetadata) {
        if (interceptorKind == InterceptorKind.INTRODUCTION) {
            if (annotationMetadata.hasStereotype(Adapter.class)) {
                return new MethodInterceptor[] {new AdapterIntroduction(beanContext, method)};
            } else {
                throw new IllegalStateException("At least one @Introduction method interceptor required, but missing for method: " + method.getDescription(true) + ". Check if your @Introduction stereotype annotation is marked with @Retention(RUNTIME) and @InterceptorBean(..) with the interceptor type. Otherwise do not load @Introduction beans if their interceptor definitions are missing!");

            }
        } else {
            return ZERO_METHOD_INTERCEPTORS;
        }
    }

    @SuppressWarnings("unchecked")
    private <T> Interceptor<T, ?>[] findInterceptors(Class<?> declaringType,
                                                     Collection<BeanRegistration<Interceptor<T, ?>>> interceptors,
                                                     ExactInterceptorBindingQualifier<?> interceptPoint,
                                                     boolean selectMethodInterceptor,
                                                     boolean selectConstructorInterceptor) {
        BeanRegistration<Interceptor<T, ?>> singleRegistration = null;
        List<BeanRegistration<Interceptor<T, ?>>> selectedInterceptorRegistrations = null;
        for (BeanRegistration<Interceptor<T, ?>> beanRegistration : interceptors) {
            Interceptor<T, ?> bean = beanRegistration.getBean();
            if (!matchesInterceptorKind(bean, selectMethodInterceptor, selectConstructorInterceptor)) {
                continue;
            }
            if (selectInterceptor(declaringType, interceptPoint, beanRegistration, bean)) {
                if (singleRegistration == null && selectedInterceptorRegistrations == null) {
                    singleRegistration = beanRegistration;
                } else {
                    if (selectedInterceptorRegistrations == null) {
                        selectedInterceptorRegistrations = new ArrayList<>(interceptors.size());
                        selectedInterceptorRegistrations.add(singleRegistration);
                        singleRegistration = null;
                    }
                    selectedInterceptorRegistrations.add(beanRegistration);
                }
            }
        }
        if (singleRegistration != null) {
            return new Interceptor[] {singleRegistration.getBean()};
        }
        if (selectedInterceptorRegistrations == null) {
            return ZERO_INTERCEPTORS;
        }
        selectedInterceptorRegistrations.sort(OrderUtil.ORDERED_COMPARATOR);
        int size = selectedInterceptorRegistrations.size();
        Interceptor<T, ?>[] result = new Interceptor[size];
        for (int i = 0; i < size; i++) {
            result[i] = selectedInterceptorRegistrations.get(i).getBean();
        }
        return result;
    }

    private static boolean matchesInterceptorKind(Interceptor<?, ?> bean,
                                                  boolean selectMethodInterceptor,
                                                  boolean selectConstructorInterceptor) {
        return selectMethodInterceptor && (bean instanceof MethodInterceptor || !(bean instanceof ConstructorInterceptor))
            || selectConstructorInterceptor && (bean instanceof ConstructorInterceptor || !(bean instanceof MethodInterceptor));
    }

    private <T> boolean selectInterceptor(Class<?> declaringType,
                                          ExactInterceptorBindingQualifier<?> interceptPoint,
                                          BeanRegistration<Interceptor<T, ?>> beanRegistration,
                                          Interceptor<T, ?> bean) {
        if (bean instanceof ConstructorInterceptor) {
            final List<Argument<?>> typeArgs = beanRegistration.getBeanDefinition().getTypeArguments(ConstructorInterceptor.class);
            if (!typeArgs.isEmpty()) {
                final Class<?> applicableType = typeArgs.iterator().next().getType();
                if (!applicableType.isAssignableFrom(declaringType)) {
                    return false;
                }
            }
        }

        // does the annotation metadata contain @InterceptorBinding(interceptorType=SomeInterceptor.class)
        // this behaviour is in place for backwards compatible for the old @Type(SomeInterceptor.class) approach
        // In this case we don't care about any qualifiers
        if (interceptPoint.matchesInterceptorType(bean)) {
            return true;
        }
        // every binding declared on the interceptor must apply at the intercept point
        return interceptPoint.matches(beanRegistration.getBeanDefinition().getAnnotationMetadata());
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T> Interceptor<T, T>[] resolveConstructorInterceptors(
        BeanConstructor<T> constructor,
        Collection<BeanRegistration<Interceptor<T, T>>> interceptors) {
        if (interceptors.isEmpty()) {
            return ZERO_INTERCEPTORS;
        }
        instrumentAnnotationMetadata(beanContext, constructor);
        final AnnotationMetadata annotationMetadata = constructor.getAnnotationMetadata();
        final Collection<AnnotationValue<?>> applicableBindings
            = AbstractInterceptorChain.resolveInterceptorValues(
            annotationMetadata,
            InterceptorKind.AROUND_CONSTRUCT
        );
        if (applicableBindings.isEmpty()) {
            return ZERO_INTERCEPTORS;
        }
        final Interceptor<T, T>[] resolvedInterceptors = (Interceptor<T, T>[]) findInterceptors(
            constructor.getDeclaringBeanType(),
            (Collection) interceptors,
            ExactInterceptorBindingQualifier.of(annotationMetadata, InterceptorKind.AROUND_CONSTRUCT, applicableBindings),
            false,
            true
        );
        if (LOG.isTraceEnabled()) {
            LOG.trace("Resolved {} {} interceptors out of a possible {} for constructor: {} - {}", resolvedInterceptors.length, InterceptorKind.AROUND_CONSTRUCT, interceptors.size(), constructor.getDeclaringBeanType(), constructor.getDescription(true));
            for (int i = 0; i < resolvedInterceptors.length; i++) {
                Interceptor<?, ?> resolvedInterceptor = resolvedInterceptors[i];
                LOG.trace("Interceptor {} - {}", i, resolvedInterceptor);
            }
        }
        return resolvedInterceptors;
    }

    private static void instrumentAnnotationMetadata(BeanContext beanContext, Object method) {
        if (method instanceof BeanContextConfigurable ctxConfigurable) {
            ctxConfigurable.configure(beanContext);
        }
        if (beanContext instanceof ApplicationContext applicationContext && method instanceof EnvironmentConfigurable environmentConfigurable) {
            // ensure metadata is environment aware
            if (environmentConfigurable.hasPropertyExpressions()) {
                environmentConfigurable.configure(applicationContext.getEnvironment());
            }
        }
    }
}
