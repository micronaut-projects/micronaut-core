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
import io.micronaut.aop.InterceptorKind;
import io.micronaut.aop.InterceptorRegistry;
import io.micronaut.aop.internal.intercepted.InterceptedMethodUtil;
import io.micronaut.context.BeanContext;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.MethodExecutionHandle;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;

/**
 * The method an {@link io.micronaut.aop.Adapter} delegates to, on the bean that declares it.
 *
 * <p>A bean class with an advised method is proxied, so calling the method applies its advice. A bean that a factory
 * produces is only proxied if the bean itself is advised, not for the advice of its methods. The advice of the adapted
 * method, such as {@code @Async} on an event listener, is applied here in that case.</p>
 */
final class AdaptedMethod {

    private final BeanContext beanContext;
    private final MethodExecutionHandle<Object, Object> executionHandle;
    private final boolean advised;
    private volatile Interceptor<Object, Object> @Nullable [] interceptors;

    @SuppressWarnings("unchecked")
    AdaptedMethod(BeanContext beanContext, MethodExecutionHandle<?, ?> executionHandle) {
        this.beanContext = beanContext;
        this.executionHandle = (MethodExecutionHandle<Object, Object>) executionHandle;
        this.advised = InterceptedMethodUtil.hasAroundStereotype(executionHandle.getExecutableMethod().getAnnotationMetadata());
    }

    @Nullable Object invoke(@Nullable Object... arguments) {
        if (advised) {
            Object target = executionHandle.getTarget();
            if (!(target instanceof Intercepted)) {
                return new MethodInterceptorChain<>(resolveInterceptors(), target, executionHandle.getExecutableMethod(), arguments).proceed();
            }
        }
        return executionHandle.invoke(arguments);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private Interceptor<Object, Object>[] resolveInterceptors() {
        Interceptor<Object, Object>[] resolved = this.interceptors;
        if (resolved == null) {
            ExecutableMethod<Object, Object> method = executionHandle.getExecutableMethod();
            resolved = (Interceptor[]) beanContext.getBean(InterceptorRegistry.ARGUMENT).resolveInterceptors(
                method,
                new ArrayList(beanContext.getBeanRegistrations(
                    Interceptor.ARGUMENT,
                    Qualifiers.byInterceptorBinding(method.getAnnotationMetadata())
                )),
                InterceptorKind.AROUND
            );
            this.interceptors = resolved;
        }
        return resolved;
    }
}
