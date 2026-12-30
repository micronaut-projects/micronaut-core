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
package io.micronaut.aop.chain;

import io.micronaut.aop.Intercepted;
import io.micronaut.aop.Interceptor;
import io.micronaut.aop.InterceptorRegistry;
import io.micronaut.aop.internal.intercepted.InterceptedMethodUtil;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.DefaultBeanContext;
import io.micronaut.context.Qualifier;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

/**
 * The method of a bean produced by a factory that an {@link io.micronaut.aop.Adapter} delegates to.
 *
 * <p>A bean class with an advised method is proxied, so calling the method applies its advice. A bean that a factory
 * produces is only proxied if the bean itself is advised, not for the advice of its methods. The advice of the adapted
 * method, such as {@code @Async} on an event listener, is applied here in that case.</p>
 */
final class AdaptedMethod {

    private final Supplier<BeanRegistration<Object>> beanResolver;
    private final ExecutableMethod<Object, Object> method;
    private final @Nullable TargetInterceptors interceptors;

    /**
     * @param beanContext The bean context
     * @param beanResolver Resolves the bean in its scope, see {@link #resolve}
     * @param method The adapted method
     * @param unappliedAdvice Whether to apply the advice of the method, see {@link #isUnappliedAdvice}
     */
    AdaptedMethod(BeanContext beanContext, Supplier<BeanRegistration<Object>> beanResolver, ExecutableMethod<Object, Object> method, boolean unappliedAdvice) {
        this.beanResolver = beanResolver;
        this.method = method;
        this.interceptors = unappliedAdvice
            ? new InterceptorCandidateResolver(beanContext.getBean(InterceptorRegistry.ARGUMENT))
                .targetInterceptors(beanContext, new ExecutableMethod[] {method}, false, null)
            : null;
    }

    /**
     * Resolves the registration that the bean is destroyed with, as a proxy resolves the one of its target: that of the
     * singleton scope or the one a custom scope stores for this definition, even if another bean is the same instance.
     */
    static <T> BeanRegistration<T> resolve(BeanContext beanContext, BeanDefinition<T> definition, Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return beanContext instanceof DefaultBeanContext defaultBeanContext
            ? defaultBeanContext.getProxyTargetBeanRegistration(null, definition, beanType, qualifier)
            : beanContext.getBeanRegistration(definition);
    }

    /**
     * Whether the method has advice that calling it on the bean does not apply, since a factory produces the bean and it
     * is not a proxy. A bean class with an advised method always applies the advice itself, also if its proxy is created
     * at runtime and does not implement {@link Intercepted}.
     */
    static boolean isUnappliedAdvice(BeanDefinition<?> definition, ExecutableMethod<?, ?> method) {
        return InterceptedMethodUtil.hasAroundStereotype(method.getAnnotationMetadata())
            && !definition.isProxy()
            && !Intercepted.class.isAssignableFrom(definition.getBeanType())
            && definition.getDeclaringType().filter(declaringType -> declaringType != definition.getBeanType()).isPresent();
    }

    /**
     * Resolves the bean in its scope.
     */
    BeanRegistration<Object> resolveBean() {
        return beanResolver.get();
    }

    /**
     * Resolves the bean in its scope and invokes the method on it.
     */
    @Nullable Object invoke(@Nullable Object... arguments) {
        BeanRegistration<Object> registration = resolveBean();
        return invoke(registration, registration.getBean(), arguments);
    }

    /**
     * Invokes the method on the given bean, if there is one: a factory method that is nullable can produce none.
     */
    @SuppressWarnings("unchecked")
    @Nullable Object invoke(BeanRegistration<Object> registration, @Nullable Object bean, @Nullable Object... arguments) {
        if (bean == null) {
            return null;
        }
        if (interceptors == null || bean instanceof Intercepted) {
            return method.invoke(bean, arguments);
        }
        // The interceptors are dependents of the bean, as those of a proxy are of its target
        Interceptor<Object, Object>[] selected = (Interceptor<Object, Object>[]) interceptors.resolve(registration, bean)[0];
        return new MethodInterceptorChain<>(selected, bean, method, arguments).proceed();
    }
}
