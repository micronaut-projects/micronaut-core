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
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import org.jspecify.annotations.Nullable;

/**
 * The method of a bean produced by a factory that an {@link io.micronaut.aop.Adapter} delegates to.
 *
 * <p>A bean class with an advised method is proxied, so calling the method applies its advice. A bean that a factory
 * produces is only proxied if the bean itself is advised, not for the advice of its methods. The advice of the adapted
 * method, such as {@code @Async} on an event listener, is applied here in that case.</p>
 */
final class AdaptedMethod {

    private final BeanContext beanContext;
    private final BeanDefinition<Object> definition;
    private final ExecutableMethod<Object, Object> method;
    private final @Nullable TargetInterceptors interceptors;

    @SuppressWarnings("unchecked")
    AdaptedMethod(BeanContext beanContext, BeanDefinition<?> definition, ExecutableMethod<?, ?> method) {
        this.beanContext = beanContext;
        this.definition = (BeanDefinition<Object>) definition;
        this.method = (ExecutableMethod<Object, Object>) method;
        this.interceptors = isUnappliedAdvice(definition, method)
            ? new InterceptorCandidateResolver(beanContext.getBean(InterceptorRegistry.ARGUMENT))
                .targetInterceptors(beanContext, new ExecutableMethod[] {method}, false, null)
            : null;
    }

    /**
     * Whether the method has advice that calling it on the bean does not apply, since the bean is not a proxy.
     */
    static boolean isUnappliedAdvice(BeanDefinition<?> definition, ExecutableMethod<?, ?> method) {
        return InterceptedMethodUtil.hasAroundStereotype(method.getAnnotationMetadata())
            && !Intercepted.class.isAssignableFrom(definition.getBeanType());
    }

    /**
     * Resolves the bean in its scope.
     */
    BeanRegistration<Object> resolveBean() {
        return beanContext.getBeanRegistration(definition);
    }

    /**
     * Resolves the bean in its scope and invokes the method on it.
     */
    @Nullable Object invoke(@Nullable Object... arguments) {
        return invoke(resolveBean(), arguments);
    }

    /**
     * Invokes the method on the given bean.
     */
    @SuppressWarnings("unchecked")
    @Nullable Object invoke(BeanRegistration<Object> registration, @Nullable Object... arguments) {
        Object bean = registration.getBean();
        if (interceptors == null || bean instanceof Intercepted) {
            return method.invoke(bean, arguments);
        }
        // The interceptors are dependents of the bean, as those of a proxy are of its target
        Interceptor<Object, Object>[] selected = (Interceptor<Object, Object>[]) interceptors.resolve(registration, bean)[0];
        return new MethodInterceptorChain<>(selected, bean, method, arguments).proceed();
    }
}
