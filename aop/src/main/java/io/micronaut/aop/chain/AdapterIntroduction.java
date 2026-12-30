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
package io.micronaut.aop.chain;

import io.micronaut.aop.Adapter;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.Qualifier;
import io.micronaut.context.exceptions.DisabledBeanException;
import io.micronaut.context.exceptions.NoSuchBeanException;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.ExecutionHandle;
import io.micronaut.inject.MethodExecutionHandle;
import io.micronaut.inject.qualifiers.Qualifiers;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import static io.micronaut.aop.Adapter.InternalAttributes.ADAPTED_ARGUMENT_TYPES;
import static io.micronaut.aop.Adapter.InternalAttributes.ADAPTED_BEAN;
import static io.micronaut.aop.Adapter.InternalAttributes.ADAPTED_METHOD;
import static io.micronaut.aop.Adapter.InternalAttributes.ADAPTED_PRODUCER;
import static io.micronaut.aop.Adapter.InternalAttributes.ADAPTED_QUALIFIER;

/**
 * Internal class that implements introduction advice for the {@link io.micronaut.aop.Adapter} annotation.
 *
 * @author graemerocher
 * @since 1.0
 */
@Internal
final class AdapterIntroduction implements MethodInterceptor<Object, Object> {

    /**
     * The method to delegate to, or {@code null} if the adapted beans are produced by a factory.
     */
    private final @Nullable ExecutionHandle<?, ?> executionHandle;
    /**
     * Used instead of the handle if calling the method does not apply its advice.
     */
    private final @Nullable AdaptedMethod advisedMethod;
    private final @Nullable Supplier<List<AdaptedMethod>> producedMethods;

    /**
     * Default constructor.
     *
     * @param beanContext The bean context
     * @param method The target method
     */
    @SuppressWarnings("unchecked")
    AdapterIntroduction(BeanContext beanContext, ExecutableMethod<?, ?> method) {
        AnnotationValue<Adapter> adapterAnnotationValue = method.getAnnotation(Adapter.class);
        if (adapterAnnotationValue == null) {
            throw new IllegalStateException("Adapter method must have @Adapter annotation");
        }
        Class<?> beanType = adapterAnnotationValue.classValue(ADAPTED_BEAN).orElse(null);
        if (beanType == null) {
            throw new IllegalStateException("No bean type to adapt found in Adapter configuration for method: " + method);
        }

        String beanMethod = adapterAnnotationValue.stringValue(ADAPTED_METHOD).orElse(null);
        if (StringUtils.isEmpty(beanMethod)) {
            throw new IllegalStateException("No bean method to adapt found in Adapter configuration for method: " + method);
        }

        String beanQualifier = adapterAnnotationValue.stringValue(ADAPTED_QUALIFIER).orElse(null);
        Class<?>[] argumentTypes = adapterAnnotationValue.classValues(ADAPTED_ARGUMENT_TYPES);
        Class<?>[] methodArgumentTypes = method.getArgumentTypes();
        Class<?>[] arguments = argumentTypes.length == methodArgumentTypes.length ? argumentTypes : methodArgumentTypes;
        String producer = adapterAnnotationValue.stringValue(ADAPTED_PRODUCER).orElse(null);
        if (producer != null) {
            this.executionHandle = null;
            this.advisedMethod = null;
            this.producedMethods = SupplierUtil.memoized(() -> findProduced(beanContext, beanType, producer, beanMethod, arguments));
            return;
        }
        this.producedMethods = null;
        Class<Object> adaptedType = (Class<Object>) beanType;
        Qualifier<Object> qualifier = StringUtils.isNotEmpty(beanQualifier) ? Qualifiers.byName(beanQualifier) : null;
        Optional<MethodExecutionHandle<Object, Object>> foundHandle = qualifier != null
            ? beanContext.findExecutionHandle(adaptedType, qualifier, beanMethod, arguments)
            : beanContext.findExecutionHandle(adaptedType, beanMethod, arguments);
        MethodExecutionHandle<Object, Object> handle = foundHandle
            .orElseThrow(() -> new IllegalStateException("Cannot adapt method [" + method + "]. Target method [" + beanMethod + "] not found on bean " + beanType));
        BeanDefinition<Object> definition = beanContext.getBeanDefinition(adaptedType, qualifier);
        ExecutableMethod<Object, Object> adaptedMethod = handle.getExecutableMethod();
        this.executionHandle = handle;
        this.advisedMethod = AdaptedMethod.isUnappliedAdvice(definition, adaptedMethod)
            ? new AdaptedMethod(beanContext, () ->
                AdaptedMethod.resolve(beanContext, beanContext.getBeanDefinition(adaptedType, qualifier), Argument.of(adaptedType), qualifier), adaptedMethod, true)
            : null;
    }

    @Nullable
    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        if (advisedMethod != null) {
            return advisedMethod.invoke(context.getParameterValues());
        }
        if (executionHandle != null) {
            return executionHandle.invoke(context.getParameterValues());
        }
        for (AdaptedMethod producedMethod : Objects.requireNonNull(producedMethods).get()) {
            BeanRegistration<Object> registration;
            try {
                registration = producedMethod.resolveBean();
            } catch (NoSuchBeanException | DisabledBeanException e) {
                // The factory disabled the bean
                continue;
            }
            producedMethod.invoke(registration, registration.bean(), context.getParameterValues());
        }
        // Only an interface whose method returns nothing is adapted to a produced bean
        return null;
    }

    /**
     * Finds the method on the available beans of one factory method or field. There can be none, for example because the
     * bean is replaced or a requirement is not met, or several, for example with
     * {@link io.micronaut.context.annotation.EachBean}.
     */
    @SuppressWarnings("unchecked")
    private static List<AdaptedMethod> findProduced(BeanContext beanContext,
                                                    Class<?> beanType,
                                                    String producer,
                                                    String beanMethod,
                                                    Class<?>[] arguments) {
        List<AdaptedMethod> methods = new ArrayList<>();
        for (BeanDefinition<?> beanDefinition : beanContext.getBeanDefinitions(beanType)) {
            ExecutableMethod<?, ?> executableMethod = beanDefinition.findMethod(beanMethod, arguments).orElse(null);
            if (executableMethod != null && producer.equals(executableMethod.stringValue(Adapter.class, ADAPTED_PRODUCER).orElse(null))) {
                BeanDefinition<Object> definition = (BeanDefinition<Object>) beanDefinition;
                Qualifier<Object> declaredQualifier = definition.getDeclaredQualifier();
                // A bean for any qualifier is the one a lookup without a qualifier returns
                Qualifier<Object> qualifier = Qualifiers.any().equals(declaredQualifier) ? null : declaredQualifier;
                methods.add(new AdaptedMethod(
                    beanContext,
                    () -> AdaptedMethod.resolve(beanContext, definition, definition.asArgument(), qualifier),
                    (ExecutableMethod<Object, Object>) executableMethod,
                    AdaptedMethod.isUnappliedAdvice(definition, executableMethod)
                ));
            }
        }
        return methods;
    }
}
