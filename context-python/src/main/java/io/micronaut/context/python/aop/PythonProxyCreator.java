/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.context.python.aop;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.aop.Adapter;
import io.micronaut.aop.AroundConstruct;
import io.micronaut.aop.Interceptor;
import io.micronaut.aop.InterceptorBinding;
import io.micronaut.aop.InterceptorKind;
import io.micronaut.aop.chain.MethodInterceptorChain;
import io.micronaut.aop.runtime.RuntimeProxyCreator;
import io.micronaut.aop.runtime.RuntimeProxyDefinition;
import io.micronaut.context.python.PythonContextRuntime;
import io.micronaut.context.python.PythonCoercion;
import io.micronaut.context.python.PythonConversion;
import io.micronaut.context.python.PooledValueCoercible;
import io.micronaut.context.python.PythonInvocation;
import io.micronaut.context.python.PythonAsyncioRuntime;
import io.micronaut.context.python.PythonPublishers;
import io.micronaut.context.BeanContext;
import io.micronaut.context.python.GraalPyHostAccessFactory;
import io.micronaut.context.python.TargetTypeMapping;
import io.micronaut.context.python.ValueCoercible;
import io.micronaut.context.python.ValueCoercibles;
import io.micronaut.context.python.annotation.PythonClass;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.FieldInjectionPoint;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.micronaut.aop.Adapter.InternalAttributes.ADAPTED_BEAN;

/**
 * Creates Micronaut runtime proxies backed by GraalPy values.
 */
@Internal
@Singleton
@NullMarked
@SuppressWarnings({"checkstyle:InnerTypeLast", "checkstyle:MissingJavadocType"})
@Experimental
public final class PythonProxyCreator implements RuntimeProxyCreator {

    private static final String SCOPED_PROXY_FACTORY = "__micronaut_create_scoped_proxy";
    private static final String SCOPED_PROXY_BIND_JAVA_PROXY_METHOD = "_micronaut_bind_java_proxy";
    private static final String RAW_INSTANCE_FACTORY = "__micronaut_create_raw_instance";
    private static final String SCOPED_PROXY_OVERRIDE_METHOD = "_micronaut_put_override";
    private static final String SCOPED_PROXY_SETTER_OVERRIDE_METHOD = "_micronaut_put_setter_override";
    private static final String SCOPED_PROXY_REGISTER_MEMBER_METHOD = "_micronaut_register_member";
    private static final String BIND_SELF_INVOCATIONS = "__micronaut_bind_self_invocations";
    private static final String IS_COROUTINE_FUNCTION = "__micronaut_is_coroutine_function";
    private static final String IS_ASYNC_GENERATOR_FUNCTION = "__micronaut_is_async_generator_function";
    private static final String AWAIT_STAGE = "__micronaut_await_stage";
    private static final String LIST_OF = "__micronaut_list_of";
    private static final String INTERCEPTED_CALL = "__micronaut_intercepted_call";

    /**
     * The {@code (Value)} constructor of a generated wrapper type, or empty for any other type, looked
     * up once per class: every argument and result of an advised call is boxed, and most target types
     * ({@code String}, {@code Long}, {@code Object}, ...) have no such constructor.
     */
    private static final ClassValue<Optional<Constructor<?>>> VALUE_CONSTRUCTORS = new ClassValue<>() {
        @Override
        protected Optional<Constructor<?>> computeValue(Class<?> type) {
            try {
                return Optional.of(type.getDeclaredConstructor(Value.class));
            } catch (NoSuchMethodException e) {
                return Optional.empty();
            }
        }
    };

    private final Map<Class<?>, TargetTypeMapping<?>> targetTypeMappings;

    public PythonProxyCreator(Collection<TargetTypeMapping<?>> targetTypeMappings, BeanContext beanContext) {
        Map<Class<?>, TargetTypeMapping<?>> byType = new HashMap<>();
        for (TargetTypeMapping<?> mapping : GraalPyHostAccessFactory.mergeTargetTypeMappings(targetTypeMappings, beanContext.getClassLoader())) {
            // the first mapping of a type wins, as it did when the mappings were scanned in order
            byType.putIfAbsent(mapping.targetType(), mapping);
        }
        this.targetTypeMappings = byType;
    }

    @Override
    public <T> T createProxy(RuntimeProxyDefinition<T> proxyDefinition) {
        if (proxyDefinition.introduction()) {
            return createIntroductionProxy(proxyDefinition);
        }
        if (proxyDefinition.proxyTarget()) {
            return createProxyTargetProxy(proxyDefinition);
        }
        throw new IllegalStateException("Python runtime proxies require proxyTarget=true");
    }

    private <T> T createIntroductionProxy(RuntimeProxyDefinition<T> proxyDefinition) {
        // one execution frame from the class lookup to the finished proxy: a close selected midway
        // refuses the whole creation instead of racing its member writes
        return PythonContextRuntime.withExecutionFrame(PythonContextRuntime.getContext(), () -> createIntroductionProxyInFrame(proxyDefinition));
    }

    private <T> T createIntroductionProxyInFrame(RuntimeProxyDefinition<T> proxyDefinition) {
        PythonContextRuntime.PythonClassReference classReference = resolvePythonClassReference(proxyDefinition);
        Value value = PythonContextRuntime.findClass(classReference);
        AtomicReference<@Nullable Object> targetBeanRef = new AtomicReference<>();
        Map<String, List<RuntimeProxyDefinition.InterceptedMethod<T>>> interceptedMethodsByName = new LinkedHashMap<>();
        for (RuntimeProxyDefinition.InterceptedMethod<T> interceptedMethod : proxyDefinition.interceptedMethods()) {
            interceptedMethodsByName.computeIfAbsent(
                interceptedMethod.executableMethod().getMethodName(),
                ignored -> new ArrayList<>()
            ).add(interceptedMethod);
        }
        Value interceptedCall = PythonContextRuntime.helper(value.getContext(), INTERCEPTED_CALL);
        Map<String, Value> introductionFunctions = new LinkedHashMap<>();
        List<RuntimeProxyDefinition.InterceptedMethod<T>> staticallyIntercepted = new ArrayList<>();
        for (Map.Entry<String, List<RuntimeProxyDefinition.InterceptedMethod<T>>> entry : interceptedMethodsByName.entrySet()) {
            String methodName = entry.getKey();
            List<RuntimeProxyDefinition.InterceptedMethod<T>> interceptedMethods = entry.getValue()
                .stream()
                .map(interceptedMethod -> withoutConcreteIntroductionInterceptors(proxyDefinition, interceptedMethod))
                .toList();
            staticallyIntercepted.addAll(interceptedMethods);
            Value originalFunction = PythonInvocation.getRawClassMember(value, methodName);
            ProxyExecutable proxiedFunction = createProxiedFunction(
                true,
                true,
                value,
                null,
                null,
                targetBeanRef,
                methodSelector(methodName, interceptedMethods),
                originalFunction
            );
            // bound through the signature the class declares, before the abstract methods are stubbed
            introductionFunctions.put(methodName, interceptedCall.execute(originalFunction, proxiedFunction));
        }
        PythonContextRuntime.prepareIntroductionClass(classReference, value);
        Class<T> type = proxyDefinition.proxyBeanDefinition().getBeanType();
        Value targetValue = newIntroductionTarget(proxyDefinition, value);
        T target = box(type, targetValue);
        if (target == null) {
            throw new IllegalStateException("Introduction proxy target cannot be null");
        }
        targetBeanRef.set(target);
        for (Map.Entry<String, Value> entry : introductionFunctions.entrySet()) {
            targetValue.putMember(entry.getKey(), entry.getValue());
        }
        if (target instanceof StaticAdviceTarget advised) {
            // the generated class runs the chain of an introduced method in Java when called from Java
            advised.bindStaticAdvice(StaticAdvice.introduction(proxyDefinition, staticallyIntercepted, () -> target));
        }
        return target;
    }

    private Value newIntroductionTarget(RuntimeProxyDefinition<?> proxyDefinition, Value pythonClass) {
        if (isAdapterIntroduction(proxyDefinition)) {
            return rawInstanceFactory(pythonClass.getContext()).execute(pythonClass);
        }
        return pythonClass.newInstance(PythonCoercion.coerceArgumentsToContext(
            pythonClass.getContext(),
            proxyDefinition.constructorValues()
        ));
    }

    private boolean isAdapterIntroduction(RuntimeProxyDefinition<?> proxyDefinition) {
        for (RuntimeProxyDefinition.InterceptedMethod<?> interceptedMethod : proxyDefinition.interceptedMethods()) {
            if (interceptedMethod.executableMethod().classValue(Adapter.class, ADAPTED_BEAN).isPresent()) {
                return true;
            }
        }
        return false;
    }

    private static <T> RuntimeProxyDefinition.InterceptedMethod<T> withoutConcreteIntroductionInterceptors(
        RuntimeProxyDefinition<T> proxyDefinition,
        RuntimeProxyDefinition.InterceptedMethod<T> interceptedMethod) {
        if (interceptedMethod.executableMethod().isAbstract()) {
            return interceptedMethod;
        }
        Interceptor<T, Object>[] interceptors = interceptedMethod.interceptors();
        if (interceptors.length == 0) {
            return interceptedMethod;
        }
        Set<String> introductionOnlyBindings = introductionOnlyBindings(interceptedMethod.executableMethod());
        if (introductionOnlyBindings.isEmpty()) {
            return interceptedMethod;
        }
        List<Interceptor<T, Object>> filteredInterceptors = new ArrayList<>(interceptors.length);
        for (Interceptor<T, Object> interceptor : interceptors) {
            if (!hasAnyBinding(proxyDefinition, interceptor, introductionOnlyBindings)) {
                filteredInterceptors.add(interceptor);
            }
        }
        if (filteredInterceptors.size() == interceptors.length) {
            return interceptedMethod;
        }
        // Runtime introduction definitions resolve concrete methods as around interceptors plus
        // introduction interceptors. Python already has a concrete target function for these methods,
        // so introduction-only interceptors must be excluded before proxy execution.
        return new RuntimeProxyDefinition.InterceptedMethod<>(
            interceptedMethod.executableMethod(),
            filteredInterceptors.toArray(Interceptor[]::new)
        );
    }

    private static Set<String> introductionOnlyBindings(ExecutableMethod<?, ?> executableMethod) {
        Set<String> introductionBindings = bindingNames(executableMethod.getAnnotationMetadata(), InterceptorKind.INTRODUCTION);
        if (introductionBindings.isEmpty()) {
            return introductionBindings;
        }
        Set<String> aroundBindings = bindingNames(executableMethod.getAnnotationMetadata(), InterceptorKind.AROUND);
        introductionBindings.removeAll(aroundBindings);
        return introductionBindings;
    }

    private static Set<String> bindingNames(AnnotationMetadata annotationMetadata, InterceptorKind kind) {
        Set<String> bindingNames = new LinkedHashSet<>();
        for (AnnotationValue<InterceptorBinding> binding : annotationMetadata.getAnnotationValuesByType(InterceptorBinding.class)) {
            if (binding.enumValue("kind", InterceptorKind.class).orElse(InterceptorKind.AROUND) == kind) {
                binding.stringValue().ifPresent(bindingNames::add);
            }
        }
        return bindingNames;
    }

    private static <T> boolean hasAnyBinding(
        RuntimeProxyDefinition<T> proxyDefinition,
        Interceptor<T, Object> interceptor,
        Set<String> bindingNames) {
        BeanDefinition<?> interceptorDefinition = proxyDefinition.beanContext()
            .findBeanDefinition(interceptor.getClass())
            .orElse(null);
        if (interceptorDefinition == null) {
            return false;
        }
        for (AnnotationValue<InterceptorBinding> binding : interceptorDefinition.getAnnotationMetadata().getAnnotationValuesByType(InterceptorBinding.class)) {
            if (binding.stringValue().filter(bindingNames::contains).isPresent()) {
                return true;
            }
        }
        return false;
    }

    private <T> T createProxyTargetProxy(RuntimeProxyDefinition<T> proxyDefinition) {
        return PythonContextRuntime.withExecutionFrame(PythonContextRuntime.getContext(), () -> createProxyTargetProxyInFrame(proxyDefinition));
    }

    private <T> T createProxyTargetProxyInFrame(RuntimeProxyDefinition<T> proxyDefinition) {
        Class<T> type = proxyDefinition.proxyBeanDefinition().getBeanType();
        if (PooledValueCoercible.class.isAssignableFrom(type)) {
            return createPooledProxyTargetProxy(proxyDefinition, type);
        }
        Value pythonClass = PythonContextRuntime.findClass(resolvePythonClassReference(proxyDefinition));
        ScopedProxy<T> scoped = buildProxyTargetValue(proxyDefinition, pythonClass, null);
        Value proxyValue = scoped.value();
        T proxy = box(type, proxyValue);
        if (proxy == null) {
            throw new IllegalStateException("Python proxy target cannot be null");
        }
        if (proxy instanceof StaticAdviceTarget advised) {
            // the compiled methods of the generated class run their interceptor chains in Java, ending on the target
            advised.bindStaticAdvice(new StaticAdvice<>(proxyDefinition, scoped.target()));
        }
        // the Python proxy returned to Java resolves to this proxy again, not to a new wrapper of it
        proxyValue.getMember(SCOPED_PROXY_BIND_JAVA_PROXY_METHOD).execute(new ValueCoercible.HostObjectReference(proxy));
        return proxy;
    }

    /**
     * Builds the Python scoped proxy for one context, from that context's copy of the class.
     *
     * <p>Everything here belongs to a single context: the scoped proxy value, the overrides written
     * into it, and the {@link SelfInvocationBinder} that binds the target's own methods. A pooled
     * bean therefore calls this once per context, while a bean of any other scope calls it once.
     *
     * @param proxyDefinition The proxy definition
     * @param pythonClass The class, resolved in the context the proxy is being built for
     * @param resolvedTarget The target bean, when it has already been resolved, or {@code null} to
     *                       resolve it through the proxy definition as a call needs it
     * @param <T> The bean type
     * @return The proxy value, belonging to that context, with the binder resolving its target
     */
    private <T> ScopedProxy<T> buildProxyTargetValue(RuntimeProxyDefinition<T> proxyDefinition,
                                                     Value pythonClass,
                                                     @Nullable T resolvedTarget) {
        SelfInvocationBinder<T> targetSupplier = new SelfInvocationBinder<>(proxyDefinition, pythonClass, resolvedTarget);
        Value proxyValue = createScopedProxyValue(pythonClass, () -> asValue(targetSupplier.get()));
        if (resolvedTarget == null && hasAroundConstructAdvice(proxyDefinition)) {
            // Python proxy-target AOP normally instantiates the target lazily through the scoped proxy.
            // Around-construct advice is observable at bean creation time in Micronaut, so force target
            // creation here while leaving method calls to resolve the current scoped target normally.
            //
            // Only when the caller has not resolved it already. A pooled bean runs this method once
            // per context, from a pool thread, and resolving there is what createPooledProxyTargetProxy
            // resolves up front to avoid: every call creates another prototype target that is then
            // discarded.
            proxyDefinition.targetBean();
        }
        for (String memberName : proxyMemberNames(proxyDefinition)) {
            proxyValue.getMember(SCOPED_PROXY_REGISTER_MEMBER_METHOD).execute(memberName);
        }

        Map<String, List<RuntimeProxyDefinition.InterceptedMethod<T>>> interceptedMethodsByName = new LinkedHashMap<>();
        for (RuntimeProxyDefinition.InterceptedMethod<T> interceptedMethod : proxyDefinition.interceptedMethods()) {
            interceptedMethodsByName.computeIfAbsent(
                interceptedMethod.executableMethod().getMethodName(),
                ignored -> new ArrayList<>()
            ).add(interceptedMethod);
        }
        for (Map.Entry<String, List<RuntimeProxyDefinition.InterceptedMethod<T>>> entry : interceptedMethodsByName.entrySet()) {
            String methodName = entry.getKey();
            List<RuntimeProxyDefinition.InterceptedMethod<T>> interceptedMethods = entry.getValue();
            Value originalFunction = PythonInvocation.getRawClassMember(pythonClass, methodName);
            ProxyExecutable proxiedFunction;
            if (isSyntheticPropertySetter(methodName, interceptedMethods, originalFunction)) {
                String propertyName = NameUtils.getPropertyNameForSetter(methodName);
                proxiedFunction = createProxiedPropertySetter(
                    targetSupplier,
                    propertyName,
                    methodSelector(methodName, interceptedMethods)
                );
                // JavaBean setters generated for Python attributes call Value.putMember(), which
                // reaches Python __setattr__ on runtime proxies. Register the same chain by
                // property name so Java and Python-style assignment both see property advice.
                proxyValue.getMember(SCOPED_PROXY_SETTER_OVERRIDE_METHOD).execute(propertyName, proxiedFunction);
            } else {
                MethodSelector<T> methodSelector = methodSelector(methodName, interceptedMethods);
                boolean coroutineFunction = isCoroutineFunction(pythonClass, originalFunction);
                boolean asyncGeneratorFunction = isAsyncGeneratorFunction(pythonClass, originalFunction);
                proxiedFunction = proxiedFunction(
                    false,
                    true,
                    pythonClass,
                    targetSupplier,
                    null,
                    null,
                    methodSelector,
                    originalFunction,
                    coroutineFunction,
                    asyncGeneratorFunction
                );
                if (originalFunction != null) {
                    targetSupplier.interceptedMethodAdded(methodName, methodSelector, originalFunction, coroutineFunction, asyncGeneratorFunction);
                }
            }
            proxyValue.getMember(SCOPED_PROXY_OVERRIDE_METHOD).execute(methodName, proxiedFunction);
        }
        return new ScopedProxy<>(proxyValue, targetSupplier);
    }

    /**
     * A scoped proxy value of one context and the binder that resolves its target bean.
     *
     * @param value  The proxy value
     * @param target The binder resolving the target bean, binding its self-invocations once
     * @param <T>    The bean type
     */
    private record ScopedProxy<T>(Value value, SelfInvocationBinder<T> target) {
    }

    /**
     * A proxy-target proxy for a pooled bean, which needs one Python proxy per context.
     *
     * <p>A Python proxy belongs to the context it was created in, and a pooled bean exists in every
     * context, so a single proxy cannot stand for one: a call arriving on another context would be
     * using a value of a foreign context. Creating one proxy per context on demand is what lets a
     * pooled bean carry advice at all -- without it the advice has to be dropped, which for
     * {@code @Transactional} means running with no transaction and saying nothing.
     *
     * <p>There is still exactly one Java wrapper, the one Micronaut injects. It holds the function
     * below, and each proxy it builds is bound back to that same wrapper so a proxy returning to
     * Java resolves to it rather than to a new wrapper.
     *
     * @param proxyDefinition The proxy definition
     * @param type The generated wrapper type
     * @param <T> The wrapper type
     * @return The wrapper
     */
    private <T> T createPooledProxyTargetProxy(RuntimeProxyDefinition<T> proxyDefinition, Class<T> type) {
        // The target is resolved once, here, rather than per call through the scoped proxy. A pooled
        // bean is prototype scoped, so every resolution creates a bean. Once is also all that is
        // needed: the target wrapper is itself pooled, so the one wrapper stands for an instance in
        // every context.
        T target = proxyDefinition.targetBean();
        AtomicReference<T> wrapper = new AtomicReference<>();
        PythonContextRuntime.PythonClassReference classReference = resolvePythonClassReference(proxyDefinition);
        Function<Context, Value> perContext = context -> PythonContextRuntime.withExecutionFrame(context, () -> {
            Value proxyValue = buildProxyTargetValue(
                proxyDefinition,
                PythonContextRuntime.findClass(classReference, context),
                target
            ).value();
            T created = wrapper.get();
            if (created != null) {
                proxyValue.getMember(SCOPED_PROXY_BIND_JAVA_PROXY_METHOD)
                    .execute(new ValueCoercible.HostObjectReference(created));
            }
            return proxyValue;
        });
        T proxy = newPooledWrapper(type, perContext);
        if (proxy instanceof StaticAdviceTarget advised) {
            advised.bindStaticAdvice(new StaticAdvice<>(proxyDefinition, () -> target));
        }
        wrapper.set(proxy);
        return proxy;
    }

    /**
     * Builds the wrapper of a pooled type from its generated factory.
     *
     * @param type The generated wrapper type
     * @param perContext Builds the proxy for a context
     * @param <T> The wrapper type
     * @return The wrapper
     */
    /**
     * Note for a native image: this is a reflective lookup, as {@code box}'s lookup of the
     * {@code (Value)} constructor already is, and neither is covered by generated metadata. A
     * {@code @ReflectiveAccess} on the generated method was tried and removed: the stub is written as
     * source and the annotation was not shown to reach any consumer, and claiming coverage that has
     * not been demonstrated is worse than naming the gap. Removing the reflection altogether would
     * mean the generated class registering its factory at class-initialisation time instead.
     */
    private static <T> T newPooledWrapper(Class<T> type, Function<Context, Value> perContext) {
        try {
            return type.cast(type.getDeclaredMethod("fromPooledValueFactory", Function.class).invoke(null, perContext));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException("The pooled Python type [" + type.getName() + "] has no "
                + "fromPooledValueFactory(Function) factory, so an advised pooled bean cannot be proxied per context.", e);
        } catch (IllegalAccessException | InvocationTargetException e) {
            Throwable cause = e instanceof InvocationTargetException invocation && invocation.getCause() != null
                ? invocation.getCause() : e;
            throw new IllegalStateException("Cannot build the pooled Python wrapper [" + type.getName() + "]: "
                + cause.getMessage(), cause);
        }
    }

    private static <T> boolean isSyntheticPropertySetter(
        String methodName,
        List<RuntimeProxyDefinition.InterceptedMethod<T>> interceptedMethods,
        @Nullable Value originalFunction
    ) {
        return originalFunction == null
            && NameUtils.isSetterName(methodName)
            && interceptedMethods.stream().anyMatch(method -> method.executableMethod().getArguments().length == 1);
    }

    private boolean hasAroundConstructAdvice(RuntimeProxyDefinition<?> proxyDefinition) {
        return proxyDefinition.proxyBeanDefinition().getAnnotationMetadata().hasStereotype(AroundConstruct.class)
            || proxyDefinition.proxyBeanDefinition().getConstructor().getAnnotationMetadata().hasStereotype(AroundConstruct.class);
    }

    private Set<String> proxyMemberNames(RuntimeProxyDefinition<?> proxyDefinition) {
        Set<String> memberNames = new LinkedHashSet<>();
        for (Argument<?> argument : proxyDefinition.constructorArguments()) {
            addProxyMemberName(memberNames, argument.getName());
        }
        for (Argument<?> argument : proxyDefinition.proxyBeanDefinition().getConstructor().getArguments()) {
            addProxyMemberName(memberNames, argument.getName());
        }
        for (FieldInjectionPoint<?, ?> fieldInjectionPoint : proxyDefinition.proxyBeanDefinition().getInjectedFields()) {
            addProxyMemberName(memberNames, fieldInjectionPoint.getName());
        }
        return memberNames;
    }

    private void addProxyMemberName(Set<String> memberNames, String memberName) {
        if (memberName != null && !memberName.isBlank() && !memberName.startsWith("_")) {
            memberNames.add(memberName);
        }
    }

    private PythonContextRuntime.PythonClassReference resolvePythonClassReference(RuntimeProxyDefinition<?> proxyDefinition) {
        for (RuntimeProxyDefinition.InterceptedMethod<?> interceptedMethod : proxyDefinition.interceptedMethods()) {
            Class<?> adaptedBean = interceptedMethod.executableMethod().classValue(Adapter.class, ADAPTED_BEAN).orElse(null);
            if (adaptedBean != null) {
                Optional<? extends BeanDefinition<?>> beanDefinition = proxyDefinition.beanContext()
                    .findBeanDefinition(adaptedBean);
                if (beanDefinition.isPresent()) {
                    return classReference(beanDefinition.get());
                }
            }
        }
        return classReference(proxyDefinition.proxyBeanDefinition());
    }

    private PythonContextRuntime.PythonClassReference classReference(BeanDefinition<?> beanDefinition) {
        AnnotationMetadata annotationMetadata = beanDefinition.getAnnotationMetadata();
        Optional<String> packageName = annotationMetadata.stringValue(PythonClass.class, "packageName");
        if (packageName.isPresent()) {
            return classReference(
                packageName.get(),
                annotationMetadata.stringValue(PythonClass.class, "rootName")
                    .orElseThrow(() -> new IllegalStateException("Missing generated Python class root metadata")),
                annotationMetadata.stringValues(PythonClass.class, "nestedMemberNames"),
                annotationMetadata.stringValue(PythonClass.class, "displayName")
                    .orElseThrow(() -> new IllegalStateException("Missing generated Python class display metadata")),
                annotationMetadata.stringValue(PythonClass.class, "cacheKey")
                    .orElseThrow(() -> new IllegalStateException("Missing generated Python class cache metadata"))
            );
        }
        PythonClass annotation = beanDefinition.getBeanType().getAnnotation(PythonClass.class);
        if (annotation == null) {
            throw new IllegalStateException("Missing generated Python class package metadata");
        }
        return classReference(
            annotation.packageName(),
            annotation.rootName(),
            annotation.nestedMemberNames(),
            annotation.displayName(),
            annotation.cacheKey()
        );
    }

    private PythonContextRuntime.PythonClassReference classReference(
        String packageName,
        String rootName,
        String[] nestedMemberNames,
        String displayName,
        String cacheKey) {
        return new PythonContextRuntime.PythonClassReference(
            packageName,
            rootName,
            nestedMemberNames,
            displayName,
            cacheKey
        );
    }

    private <T> ProxyExecutable createProxiedFunction(
        boolean isIntroduction,
        boolean bindOriginalFunction,
        Value owner,
        @Nullable Supplier<T> targetBeanSupplier,
        @Nullable T targetBean,
        @Nullable AtomicReference<Object> targetBeanRef,
        MethodSelector<T> methodSelector,
        @Nullable Value originalFunction
    ) {
        return proxiedFunction(
            isIntroduction,
            bindOriginalFunction,
            owner,
            targetBeanSupplier,
            targetBean,
            targetBeanRef,
            methodSelector,
            originalFunction,
            isCoroutineFunction(owner, originalFunction),
            isAsyncGeneratorFunction(owner, originalFunction)
        );
    }

    private static boolean isCoroutineFunction(Value owner, @Nullable Value originalFunction) {
        return originalFunction != null
            && PythonContextRuntime.helper(owner.getContext(), IS_COROUTINE_FUNCTION).execute(originalFunction).asBoolean();
    }

    private static boolean isAsyncGeneratorFunction(Value owner, @Nullable Value originalFunction) {
        return originalFunction != null
            && PythonContextRuntime.helper(owner.getContext(), IS_ASYNC_GENERATOR_FUNCTION).execute(originalFunction).asBoolean();
    }

    @SuppressWarnings("java:S107") // these parameters describe the complete proxy invocation context
    private <T> ProxyExecutable proxiedFunction(
        boolean isIntroduction,
        boolean bindOriginalFunction,
        Value owner,
        @Nullable Supplier<T> targetBeanSupplier,
        @Nullable T targetBean,
        @Nullable AtomicReference<Object> targetBeanRef,
        MethodSelector<T> methodSelector,
        @Nullable Value originalFunction,
        boolean coroutineFunction,
        boolean asyncGeneratorFunction
    ) {
        return args -> {
            RuntimeProxyDefinition.InterceptedMethod<T> interceptedMethod = methodSelector.find(args);
            ExecutableMethod<T, ?> executableMethod = interceptedMethod.executableMethod();
            Interceptor<T, ?>[] interceptors = interceptedMethod.interceptors();
            if (isIntroduction && executableMethod.hasStereotype(Adapter.class) && interceptors.length > 1) {
                // Core adapter introduction resolution returns method-level around interceptors plus
                // the adapter introduction. Python target methods are proxied separately, so keeping
                // those around interceptors here would apply the same Python method advice twice.
                interceptors = Arrays.copyOfRange(interceptors, interceptors.length - 1, interceptors.length);
            }
            Object[] javaArgs = fromPolyglotArray(args, executableMethod.getArguments());
            // the chain writes replaced arguments into javaArgs: keep what was boxed to tell them apart
            BoxedValue[] boxedArgs = BoxedValue.ofArguments(javaArgs, args, packsVarargs(args, executableMethod.getArguments()));
            OriginalResult originalResult = new OriginalResult();
            @SuppressWarnings("unchecked")
            T tb;
            if (targetBeanSupplier != null) {
                tb = targetBeanSupplier.get();
            } else if (targetBean != null) {
                tb = targetBean;
            } else if (targetBeanRef != null) {
                tb = (T) targetBeanRef.get();
            } else {
                tb = null;
            }
            if (tb == null) {
                throw new IllegalStateException("Target bean has not been initialized yet");
            }
            Interceptor<T, ?>[] finalInterceptors;
            if (isIntroduction && executableMethod.isAbstract()) {
                finalInterceptors = interceptors;
            } else {
                if (originalFunction == null) {
                    throw new IllegalStateException("No original function found for method: " + executableMethod);
                }
                finalInterceptors = Arrays.copyOf(interceptors, interceptors.length + 1, Interceptor[].class);
                finalInterceptors[finalInterceptors.length - 1] = invocationContext -> {
                    Value executable = bindOriginalFunction
                        ? PythonInvocation.bindPythonDescriptor(originalFunction, tb, owner)
                        : originalFunction;
                    @Nullable Object[] parameterValues = invocationContext.getParameterValues();
                    Object[] passed = toPolyglotArray(
                        args,
                        boxedArgs,
                        parameterValues,
                        executableMethod.getArguments(),
                        executable.getContext()
                    );
                    Runnable follow = () -> followPassedArguments(args, boxedArgs, parameterValues, executableMethod.getArguments(), passed);
                    Value result;
                    boolean returned = false;
                    try {
                        result = executable.execute(passed);
                        returned = true;
                    } finally {
                        if (!returned) {
                            // the function may have changed the caller's objects before it raised
                            follow.run();
                        }
                    }
                    boolean deferred = coroutineFunction || asyncGeneratorFunction;
                    if (!deferred || executableMethod.getReturnType().getType() == void.class) {
                        follow.run();
                    }
                    if (executableMethod.getReturnType().getType() == void.class) {
                        return null;
                    }
                    if (coroutineFunction
                        && Publisher.class.isAssignableFrom(executableMethod.getReturnType().getType())) {
                        // once, on the computation the subscriptions share, before any of them receives its result
                        return PythonAsyncioRuntime.toPublisher(result, started -> followStage(started, follow));
                    }
                    if (asyncGeneratorFunction
                        && Publisher.class.isAssignableFrom(executableMethod.getReturnType().getType())) {
                        return PythonPublishers.doOnTerminate(generatorPublisher(result), follow);
                    }
                    Argument<?> returnType = executableMethod.getReturnType().asArgument();
                    Value source = result;
                    boolean consumed = boxesElements(returnType) && result.isIterator();
                    Object boxed;
                    if (consumed) {
                        // boxing consumes the iterator: the caller then reads the elements taken from it
                        List<Object> taken = new ArrayList<>();
                        try {
                            boxed = boxTaken(returnType, result, taken);
                        } finally {
                            // a generator runs its body as it is consumed: the arguments take what it did, however it finished
                            follow.run();
                        }
                        source = PythonContextRuntime.helper(result.getContext(), LIST_OF).execute(ProxyArray.fromList(taken));
                    } else {
                        boxed = box(returnType, source);
                    }
                    if (deferred) {
                        // calling the function only created the coroutine: its body changes the arguments as it runs
                        boxed = followOnCompletion(boxed, follow);
                    }
                    originalResult.set(boxed, source, consumed);
                    return boxed;
                };
            }
            Object result = new MethodInterceptorChain(finalInterceptors, tb, executableMethod, javaArgs).proceed();
            if (coroutineFunction && result instanceof CompletionStage<?> stage) {
                // the caller may run in another context than the one the proxy was created in (an
                // event-loop context receives copies of the overrides): the awaitable belongs to the caller
                return awaitable(Context.getCurrent(), stage);
            }
            if (asyncGeneratorFunction && result instanceof Publisher<?> publisher) {
                return PythonAsyncioRuntime.asyncioHelper(Context.getCurrent(), "as_async_iterable").execute(publisher);
            }
            // the caller may run in another context than the one the proxy was created in, as above
            return originalResult.toPython(result, Context.getCurrent());
        };
    }

    /**
     * Whether {@link #box(Argument, Value)} reads the elements of a value of the type into a new Java
     * collection or array, which consumes an iterator or a generator.
     */
    private static boolean boxesElements(Argument<?> argument) {
        Class<?> type = argument.getType();
        if (Iterable.class.isAssignableFrom(type)) {
            return argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT) != Argument.OBJECT_ARGUMENT;
        }
        return type.isArray() && type != byte[].class;
    }

    /**
     * Box the elements of an iterator or a generator into the Java collection or array of the type, one
     * by one as they are taken: an element is boxed before the iterator advances, as a generator may
     * change the object it yielded once it resumes ({@code row[0] = 2; yield row}), so the copy holds
     * what the element held when it was yielded.
     *
     * @param argument The type, one {@link #boxesElements(Argument)} holds for
     * @param iterator The iterator
     * @param taken Receives the Python elements taken, in order; an inner iterator boxing consumes is received as an
     *              iterator over the elements taken from it
     * @return The boxed collection or array
     */
    private Object boxTaken(Argument<?> argument, Value iterator, List<Object> taken) {
        Class<?> type = argument.getType();
        Argument<?> elementType = type.isArray()
            ? argument.getFirstTypeVariable().orElseGet(() -> Argument.of(type.getComponentType()))
            : argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
        List<@Nullable Object> values = new ArrayList<>();
        while (iterator.hasIteratorNextElement()) {
            Value element = iterator.getIteratorNextElement();
            if (boxesElements(elementType) && element.isIterator()) {
                // boxing consumes an inner iterator too (iter(['a']) yielded for an Iterable[Iterable[str]]): the
                // caller reads an iterator over the elements taken from it, not the exhausted one
                List<Object> takenElements = new ArrayList<>();
                values.add(boxTaken(elementType, element, takenElements));
                taken.add(PythonContextRuntime.helper(element.getContext(), LIST_OF).execute(ProxyArray.fromList(takenElements)).getIterator());
            } else {
                taken.add(element);
                values.add(box(elementType, element));
            }
        }
        if (type.isArray()) {
            Object array = Array.newInstance(type.getComponentType(), values.size());
            for (int i = 0; i < values.size(); i++) {
                Array.set(array, i, values.get(i));
            }
            return array;
        }
        if (Set.class.isAssignableFrom(type)) {
            return new LinkedHashSet<>(values);
        }
        return values;
    }

    /**
     * The result of the original Python function of an advised method, as the terminal interceptor of
     * one call boxed it, to hand the Python value back when the chain returns it unchanged.
     */
    private static final class OriginalResult {
        @Nullable
        private BoxedValue boxed;
        @Nullable
        private Value python;
        /**
         * Whether the function returned an iterator that boxing consumed, and {@link #python} is the
         * list of the elements taken from it, the Python objects themselves.
         */
        private boolean consumed;

        void set(@Nullable Object boxed, Value python, boolean consumed) {
            this.boxed = BoxedValue.of(boxed);
            this.python = python;
            this.consumed = consumed;
        }

        /**
         * The value the Python caller receives for the result of the chain: the value the original
         * function returned when no interceptor replaced it, so the caller gets what it would without
         * advice (the same object, a {@code dict} in its order, {@code None}), or an iterator over the
         * elements of the iterator or generator it returned when boxing consumed that, the objects it
         * yielded; an iterator over the elements of the collection the interceptors changed or returned
         * instead when boxing consumed one, as the caller of a generator reads one; a generated wrapper
         * as the host object it is, as Java hands one to Python, so writes reach the state Java holds;
         * anything else converted to the context of the caller.
         */
        Object toPython(@Nullable Object result, Context context) {
            Value original = python;
            BoxedValue boxedResult = boxed;
            if (original != null && boxedResult != null && boxedResult.isUnchanged(result)
                && context.equals(original.getContext())) {
                return consumed ? original.getIterator() : original;
            }
            if (result instanceof ValueCoercible) {
                return result;
            }
            if (consumed && result != null && (result instanceof Iterable<?> || result.getClass().isArray())) {
                // the function returned an iterator, and so does the call: over the elements the interceptors
                // left in the boxed collection, or put in the one they returned instead
                Value elements = context.asValue(PythonCoercion.coerceAdvisedValue(result, context, null));
                return elements.hasIterator() ? elements.getIterator() : elements;
            }
            return PythonCoercion.coerceAdvisedValue(result, context, null);
        }
    }

    /**
     * The interceptor chain of an {@code async def} method exchanges a {@link CompletionStage}, as it
     * does for a Java bean. A Python caller of the proxy, {@code self} included, awaits the method, so
     * the stage is handed back as an awaitable that turns it into an asyncio future on the loop that
     * awaits it. The awaitable carries the stage, which the generated Java bridge hands back to a Java
     * caller as it is ({@link PythonAsyncioRuntime#toCompletionStage(Value)}): no loop drives the stage
     * on the calling thread, and a stage completing on another thread cannot stall the caller.
     */
    private static Value awaitable(Context context, CompletionStage<?> stage) {
        return PythonContextRuntime.helper(context, AWAIT_STAGE)
            .execute(stage, (ProxyExecutable) ignored -> PythonAsyncioRuntime.toAwaitable(context, stage));
    }

    @SuppressWarnings("unchecked")
    private static Publisher<Object> generatorPublisher(Value generator) {
        return PythonAsyncioRuntime.generatorToPublisher(generator);
    }

    /**
     * The result of an {@code async def} whose arguments follow what its body did to the caller's
     * objects once it finished: the stage completes, or the publisher terminates, only after the copies
     * the interceptors hold were brought up to date, so an interceptor reading them in a completion
     * callback sees the changes. Cancelling the returned stage cancels the coroutine, as cancelling the
     * stage of the coroutine does.
     *
     * @param result The result the terminal interceptor boxed
     * @param follow Brings the copies of the arguments up to date
     * @return The result to hand to the interceptors
     */
    private static @Nullable Object followOnCompletion(@Nullable Object result, Runnable follow) {
        if (result instanceof CompletionStage<?> stage) {
            return followStage(stage, follow);
        }
        if (result instanceof Publisher<?> publisher) {
            return PythonPublishers.doOnTerminate(publisher, follow);
        }
        follow.run();
        return result;
    }

    /**
     * A stage that completes as the given one does, once the copies of the arguments were brought up
     * to date. When that fails, the stage fails with the failure, or, when the operation failed too,
     * with the failure of the operation, the other suppressed in it.
     *
     * @param stage The operation of the coroutine
     * @param follow Brings the copies of the arguments up to date
     * @return The stage
     */
    @SuppressWarnings("java:S1181") // the stage must complete whatever the refresh throws
    static PythonAsyncioRuntime.PythonCompletableFuture followStage(CompletionStage<?> stage, Runnable follow) {
        PythonAsyncioRuntime.PythonCompletableFuture followed = new PythonAsyncioRuntime.PythonCompletableFuture();
        if (stage instanceof Future<?> future) {
            followed.setCancelCallback(() -> future.cancel(true));
        }
        stage.whenComplete((value, failure) -> {
            try {
                follow.run();
            } catch (Throwable e) {
                if (failure == null) {
                    followed.completeExceptionally(e);
                } else {
                    if (failure != e) {
                        failure.addSuppressed(e);
                    }
                    followed.completeExceptionally(failure);
                }
                return;
            }
            if (failure != null) {
                followed.completeExceptionally(failure);
            } else {
                followed.complete(value);
            }
        });
        return followed;
    }

    private <T> ProxyExecutable createProxiedPropertySetter(
        Supplier<T> targetBeanSupplier,
        String propertyName,
        MethodSelector<T> methodSelector
    ) {
        return args -> {
            RuntimeProxyDefinition.InterceptedMethod<T> interceptedMethod = methodSelector.find(args);
            ExecutableMethod<T, ?> executableMethod = interceptedMethod.executableMethod();
            Object[] javaArgs = fromPolyglotArray(args, executableMethod.getArguments());
            BoxedValue[] boxedArgs = BoxedValue.ofArguments(javaArgs, args, packsVarargs(args, executableMethod.getArguments()));
            T targetBean = targetBeanSupplier.get();
            if (targetBean == null) {
                throw new IllegalStateException("Target bean has not been initialized yet");
            }
            Interceptor<T, ?>[] interceptors = interceptedMethod.interceptors();
            Interceptor<T, ?>[] finalInterceptors = Arrays.copyOf(interceptors, interceptors.length + 1, Interceptor[].class);
            finalInterceptors[finalInterceptors.length - 1] = invocationContext -> {
                Value targetValue = asValue(targetBean);
                Object[] values = toPolyglotArray(
                    args,
                    boxedArgs,
                    invocationContext.getParameterValues(),
                    executableMethod.getArguments(),
                    targetValue.getContext()
                );
                targetValue.putMember(propertyName, values[0]);
                return null;
            };
            Object result = new MethodInterceptorChain(finalInterceptors, targetBean, executableMethod, javaArgs).proceed();
            return result instanceof ValueCoercible ? result : PythonCoercion.coerceAdvisedValue(result, Context.getCurrent(), null);
        };
    }

    private Value createScopedProxyValue(Value pythonClass, Supplier<Value> targetSupplier) {
        Value factory = PythonContextRuntime.helper(pythonClass.getContext(), SCOPED_PROXY_FACTORY);
        return factory.execute(pythonClass, (ProxyExecutable) args -> targetSupplier.get());
    }

    private Value rawInstanceFactory(Context context) {
        return PythonContextRuntime.helper(context, RAW_INSTANCE_FACTORY);
    }

    private Value asValue(Object bean) {
        if (bean instanceof ValueCoercible valueCoercible) {
            return valueCoercible.asPolyglotValue();
        }
        throw new IllegalStateException("Python proxy target must implement ValueCoercible: " + bean);
    }

    private static boolean argumentsMatch(Argument<?>[] arguments, Value[] args) {
        for (int i = 0; i < arguments.length; i++) {
            if (!ValueCoercibles.matchesArgument(args[i], arguments[i].getType())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isMoreSpecific(ExecutableMethod<?, ?> candidate, ExecutableMethod<?, ?> current) {
        Argument<?>[] candidateArguments = candidate.getArguments();
        Argument<?>[] currentArguments = current.getArguments();
        boolean moreSpecific = false;
        for (int i = 0; i < candidateArguments.length; i++) {
            Class<?> candidateType = ReflectionUtils.getWrapperType(candidateArguments[i].getType());
            Class<?> currentType = ReflectionUtils.getWrapperType(currentArguments[i].getType());
            if (candidateType.equals(currentType)) {
                continue;
            }
            if (currentType.isAssignableFrom(candidateType)) {
                // When both overloads match a Python value equally, prefer the narrower generated
                // argument type. This keeps Pageable dispatch ahead of inherited Sort dispatch.
                moreSpecific = true;
            } else if (candidateType.isAssignableFrom(currentType)) {
                return false;
            }
        }
        return moreSpecific;
    }

    private static <T> MethodSelector<T> methodSelector(
        String methodName,
        List<RuntimeProxyDefinition.InterceptedMethod<T>> methods
    ) {
        Set<Integer> arities = new HashSet<>();
        Set<Integer> overloadedArities = new HashSet<>();
        for (RuntimeProxyDefinition.InterceptedMethod<T> method : methods) {
            int arity = method.executableMethod().getArguments().length;
            if (!arities.add(arity)) {
                overloadedArities.add(arity);
            }
        }
        if (overloadedArities.isEmpty()) {
            return new SimpleMethodSelector<>(methodName, methods);
        }

        Map<Integer, List<RuntimeProxyDefinition.InterceptedMethod<T>>> overloadedMethodsByArity = new LinkedHashMap<>();
        for (RuntimeProxyDefinition.InterceptedMethod<T> method : methods) {
            int arity = method.executableMethod().getArguments().length;
            if (overloadedArities.contains(arity)) {
                overloadedMethodsByArity.computeIfAbsent(arity, ignored -> new ArrayList<>()).add(method);
            }
        }
        overloadedMethodsByArity.replaceAll((ignored, arityMethods) -> List.copyOf(arityMethods));
        return new OverloadedMethodSelector<>(methodName, methods, overloadedMethodsByArity);
    }

    private <T> @Nullable T box(Class<T> type, Value value) {
        if (value.isNull()) {
            return null;
        }
        if (value.isHostObject()) {
            Object hostObject = value.asHostObject();
            if (hostObject == null) {
                return null;
            }
            if (type.isInstance(hostObject)) {
                return type.cast(hostObject);
            }
        }
        if (type.isPrimitive()) {
            return value.as(type);
        }
        if (CompletionStage.class.isAssignableFrom(type)) {
            return type.cast(PythonAsyncioRuntime.toCompletionStage(value));
        }
        Object hostObject = PythonConversion.unwrapHostObject(value, type);
        if (hostObject != null) {
            return type.cast(hostObject);
        }
        T mappedValue = mapTargetType(type, value);
        if (mappedValue != null) {
            return mappedValue;
        }
        Constructor<?> constructor = VALUE_CONSTRUCTORS.get(type).orElse(null);
        if (constructor == null) {
            // not a generated wrapper: let the polyglot conversion decide
            return value.as(type);
        }
        try {
            return type.cast(constructor.newInstance(value));
        } catch (IllegalAccessException e) {
            return value.as(type);
        } catch (InstantiationException | InvocationTargetException e) {
            Throwable cause = e instanceof InvocationTargetException invocation && invocation.getCause() != null ? invocation.getCause() : e;
            throw new IllegalStateException("Cannot wrap Python value as [" + type.getName() + "]: " + cause.getMessage(), cause);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> @Nullable T mapTargetType(Class<T> type, Value value) {
        TargetTypeMapping<?> targetTypeMapping = targetTypeMappings.get(type);
        return targetTypeMapping == null ? null : (T) targetTypeMapping.convert(value);
    }

    @Nullable
    private Object box(Argument<?> argument, Value value) {
        if (value.isNull()) {
            return null;
        }
        Class<?> type = argument.getType();
        if (Iterable.class.isAssignableFrom(type)) {
            Argument<?> elementType = argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
            if (elementType == Argument.OBJECT_ARGUMENT) {
                return value.as(type);
            }
            List<@Nullable Object> values = new ArrayList<>();
            if (value.hasArrayElements()) {
                long size = value.getArraySize();
                for (long i = 0; i < size; i++) {
                    values.add(box(elementType, value.getArrayElement(i)));
                }
            } else if (value.hasIterator()) {
                Value iterator = value.getIterator();
                while (iterator.hasIteratorNextElement()) {
                    values.add(box(elementType, iterator.getIteratorNextElement()));
                }
            } else {
                Iterable<?> iterable = value.as(Iterable.class);
                for (Object element : iterable) {
                    values.add(box(elementType, value.getContext().asValue(element)));
                }
            }
            if (Set.class.isAssignableFrom(type)) {
                return new LinkedHashSet<>(values);
            }
            return values;
        }
        if (type == byte[].class) {
            // a Python bytes, bytearray or memoryview is a buffer, not an array of Python ints that fit a
            // byte: the host access mapping reads it, and a Java byte[] comes back as the same array
            return value.as(byte[].class);
        }
        if (type.isArray()) {
            Class<?> componentType = type.getComponentType();
            long size = value.getArraySize();
            Object array = Array.newInstance(componentType, (int) size);
            Argument<?> componentArgument = argument.getFirstTypeVariable().orElseGet(() -> Argument.of(componentType));
            for (int i = 0; i < size; i++) {
                Array.set(array, i, box(componentArgument, value.getArrayElement(i)));
            }
            return array;
        }
        return box(type, value);
    }

    /**
     * The arguments the original Python function of an advised method is called with.
     * <p>
     * An argument no interceptor replaced is the Python value the caller passed, so the function sees
     * what it would see without advice: the same object (an instance of its own class, not the Java
     * wrapper of one), the same list (an item it appends reaches the caller) and values of the standard
     * library types rather than the Java types they were boxed to. An argument an interceptor replaced
     * is converted to the context as a bridge argument is. The trailing values that were packed into a
     * Java varargs array are passed as separate positional arguments again.
     *
     * @param pythonArgs The arguments the proxy was called with
     * @param boxedArgs The Java arguments boxed from them, as they were boxed
     * @param parameterValues The arguments at the end of the interceptor chain
     * @param arguments The arguments of the method
     * @param context The context of the original function
     * @return The arguments of the Python call
     */
    private static Object[] toPolyglotArray(Value[] pythonArgs,
                                            BoxedValue[] boxedArgs,
                                            @Nullable Object[] parameterValues,
                                            Argument<?>[] arguments,
                                            Context context) {
        boolean packed = packsVarargs(pythonArgs, arguments);
        int fixed = packed ? arguments.length - 1 : parameterValues.length;
        List<Object> out = new ArrayList<>(pythonArgs.length);
        for (int i = 0; i < fixed; i++) {
            out.add(pythonArgument(pythonArgs[i], boxedArgs[i], parameterValues[i], arguments[i].getType(), context));
        }
        if (packed) {
            @Nullable Object varargs = parameterValues[fixed];
            Class<?> componentType = arguments[fixed].getType().getComponentType();
            BoxedValue boxedVarargs = boxedArgs[fixed];
            if (varargs != null && varargs == boxedVarargs.value() && Array.getLength(varargs) == pythonArgs.length - fixed) {
                // the array the arguments were packed into: an element no interceptor changed is the caller's own value
                for (int i = 0; i < pythonArgs.length - fixed; i++) {
                    Object element = Array.get(varargs, i);
                    Value pythonArg = pythonArgs[fixed + i];
                    out.add(boxedVarargs.isElementUnchanged(i, element) && passesAsItself(pythonArg, context)
                        ? pythonArg
                        : PythonCoercion.coerceAdvisedValue(element, context, componentType));
                }
            } else if (varargs != null) {
                for (Object element : PythonInvocation.withVarargs(new Object[0], varargs)) {
                    out.add(PythonCoercion.coerceAdvisedValue(element, context, componentType));
                }
            }
        }
        return out.toArray();
    }

    private static Object pythonArgument(Value pythonArg, BoxedValue boxed, @Nullable Object value, Class<?> declaredType, Context context) {
        if (boxed.isUnchanged(value) && passesAsItself(pythonArg, context)) {
            return pythonArg;
        }
        return PythonCoercion.coerceAdvisedValue(value, context, declaredType);
    }

    /**
     * Whether a Python argument can stand for the value boxed from it: it belongs to the context, and
     * boxing did not consume it, as copying a generator or another iterator into a Java collection does.
     */
    private static boolean passesAsItself(Value pythonArg, Context context) {
        return !pythonArg.isIterator() && PythonCoercion.isValueInContext(pythonArg, context);
    }

    /**
     * After the original function ran, the copies the interceptors hold of the arguments it received
     * as the caller's own objects take what the function did to those objects ({@code items.append(x)}),
     * as an interceptor of a Java bean sees what the method did to the argument they share. The elements
     * of a varargs array passed as separate arguments follow theirs one by one. A value the declared type
     * cannot hold leaves the copy as it was. It runs when the function returns or raises, and when the
     * operation of an {@code async def} completes.
     */
    private void followPassedArguments(Value[] pythonArgs,
                                       BoxedValue[] boxedArgs,
                                       @Nullable Object[] parameterValues,
                                       Argument<?>[] arguments,
                                       Object[] passed) {
        boolean packed = packsVarargs(pythonArgs, arguments);
        int fixed = packed ? arguments.length - 1 : parameterValues.length;
        for (int i = 0; i < fixed; i++) {
            // passed as itself: the copy is the value boxed, unchanged when the function was called
            BoxedValue boxed = boxedArgs[i];
            if (passed[i] == pythonArgs[i] && boxed.isCopy() && follow(arguments[i], boxed, pythonArgs[i])) {
                // a later proceed() passes the caller's object again, which now holds what the copy holds
                boxedArgs[i] = BoxedValue.of(boxed.value(), pythonArgs[i]);
            }
        }
        if (packed && passed.length == pythonArgs.length) {
            BoxedValue boxedVarargs = boxedArgs[fixed];
            Argument<?> componentArgument = componentArgument(arguments[fixed]);
            for (int i = fixed; i < pythonArgs.length; i++) {
                BoxedValue element = boxedVarargs.nested(i - fixed);
                if (element != null && passed[i] == pythonArgs[i] && follow(componentArgument, element, pythonArgs[i])) {
                    // only this element is snapshotted again: another may hold what an interceptor put there,
                    // which a later proceed() must still pass rather than the caller's own value
                    boxedVarargs.renewNested(i - fixed, pythonArgs[i]);
                }
            }
        }
    }

    /**
     * Bring the copy of an argument passed as the caller's own object up to date with that object.
     *
     * @param argument The declared argument
     * @param boxed The copy, as boxed
     * @param python The caller's object
     * @return Whether the copy holds what the caller's object holds now, and must be snapshotted again
     */
    private boolean follow(Argument<?> argument, BoxedValue boxed, Value python) {
        try {
            Object current = box(argument, python);
            // boxing returned the caller's own object (a Java list for an Object parameter): it holds the changes already
            return current != null && (current == boxed.value() || boxed.refresh(current, python));
        } catch (RuntimeException e) {
            // a value the declared type cannot hold leaves the copy as it was
            return false;
        }
    }

    /**
     * A value boxed from Python, and the elements it was boxed with when boxing copied the Python value
     * into a new Java collection or array (a typed {@code list} or {@code set} parameter, an array).
     * <p>
     * The Python value stands for the boxed one only while an interceptor has neither replaced it nor
     * changed the copy in place ({@code list.add}, an array element set): the copy is a Java object of
     * its own, and the Python value would not have the change. Other boxed values are the Python value
     * itself or write through to it (a view of a {@code dict}, a wrapper), so the reference alone tells.
     * Keeping the elements costs a shallow copy of each copied collection or array per call, and the
     * check an identity comparison of its elements.
     */
    private static final class BoxedValue {
        /**
         * The boxed value.
         */
        private final @Nullable Object value;
        /**
         * The elements of a copy as boxed, or {@code null} when the value is not a copy.
         */
        private final @Nullable Object elements;
        /**
         * The values boxed of the elements that are copies themselves, by index, or {@code null} when none is.
         */
        private final @Nullable BoxedValue @Nullable [] nested;
        /**
         * The Python value the copy was boxed from, when known.
         */
        private final @Nullable Value source;

        private BoxedValue(@Nullable Object value, @Nullable Object elements, @Nullable BoxedValue @Nullable [] nested, @Nullable Value source) {
            this.value = value;
            this.elements = elements;
            this.nested = nested;
            this.source = source;
        }

        static BoxedValue of(@Nullable Object value) {
            return of(value, null, null, 0, null);
        }

        static BoxedValue of(@Nullable Object value, Value source) {
            return of(value, source, null, 0, null);
        }

        /**
         * The boxed arguments of a call.
         *
         * @param values The Java arguments
         * @param pythonArgs The Python arguments they were boxed from
         * @param packed Whether the trailing Python arguments were packed into the last Java argument
         * @return The boxed arguments
         */
        static BoxedValue[] ofArguments(@Nullable Object[] values, Value[] pythonArgs, boolean packed) {
            BoxedValue[] boxed = new BoxedValue[values.length];
            int fixed = packed ? values.length - 1 : values.length;
            for (int i = 0; i < fixed; i++) {
                boxed[i] = of(values[i], pythonArgs[i]);
            }
            if (packed) {
                boxed[fixed] = ofVarargs(values[fixed], pythonArgs, fixed);
            }
            return boxed;
        }

        /**
         * The boxed varargs array the trailing Python arguments were packed into.
         *
         * @param array The array
         * @param pythonArgs The Python arguments
         * @param fixed The index of the first packed argument
         * @return The boxed array
         */
        static BoxedValue ofVarargs(@Nullable Object array, Value[] pythonArgs, int fixed) {
            return of(array, null, pythonArgs, fixed, null);
        }

        /**
         * @param value The boxed value
         * @param source The Python value it was boxed from, or {@code null}
         * @param elementSources The Python values its elements were boxed from, from {@code offset}, or {@code null} for the elements of {@code source}
         * @param offset The index of the Python value of the first element in {@code elementSources}
         * @param containers The copies snapshotted so far, by identity, or {@code null} when none is
         */
        private static BoxedValue of(@Nullable Object value,
                                     @Nullable Value source,
                                     Value @Nullable [] elementSources,
                                     int offset,
                                     @Nullable Set<Object> containers) {
            Object elements = elementsOfCopy(value);
            @Nullable BoxedValue[] nested = value != null && elements instanceof Object[] snapshot
                ? nestedCopies(value, snapshot, source, elementSources, offset, containers)
                : null;
            return new BoxedValue(value, elements, nested, source);
        }

        private static boolean isCopyType(Object value) {
            Class<?> type = value.getClass();
            return type == ArrayList.class || type == LinkedHashSet.class || type.isArray();
        }

        /**
         * The elements of a value that boxing copied: {@code box(Argument, Value)} builds an
         * {@link ArrayList} or a {@link LinkedHashSet} for a typed collection, and a new array.
         */
        private static @Nullable Object elementsOfCopy(@Nullable Object value) {
            if (value == null) {
                return null;
            }
            Class<?> type = value.getClass();
            if (type == ArrayList.class || type == LinkedHashSet.class) {
                return ((Collection<?>) value).toArray();
            }
            return switch (value) {
                case Object[] array -> array.clone();
                case int[] array -> array.clone();
                case long[] array -> array.clone();
                case double[] array -> array.clone();
                case float[] array -> array.clone();
                case boolean[] array -> array.clone();
                case byte[] array -> array.clone();
                case short[] array -> array.clone();
                case char[] array -> array.clone();
                default -> null;
            };
        }

        /**
         * The copies among the elements of a copy ({@code list[list[str]]}), which an interceptor may
         * change in place as well; {@code null} when there are none, the usual case. A container met
         * again (a Java list holding itself, passed to an {@code Object} parameter) is snapshotted once.
         */
        private static @Nullable BoxedValue @Nullable [] nestedCopies(Object container,
                                                                      @Nullable Object[] snapshot,
                                                                      @Nullable Value source,
                                                                      Value @Nullable [] elementSources,
                                                                      int offset,
                                                                      @Nullable Set<Object> containers) {
            @Nullable BoxedValue[] nested = null;
            Set<Object> seen = containers;
            for (int i = 0; i < snapshot.length; i++) {
                Object element = snapshot[i];
                if (element != null && isCopyType(element)) {
                    if (seen == null) {
                        seen = Collections.newSetFromMap(new IdentityHashMap<>());
                        seen.add(container);
                    }
                    if (seen.add(element)) {
                        Value elementSource = elementSources != null
                            ? elementSources[offset + i]
                            : arrayElement(source, i, snapshot.length);
                        nested = nested == null ? new BoxedValue[snapshot.length] : nested;
                        nested[i] = of(element, elementSource, null, 0, seen);
                    }
                }
            }
            return nested;
        }

        /**
         * The element of a Python sequence an element of its copy was boxed from, by position.
         */
        private static @Nullable Value arrayElement(@Nullable Value source, int index, int size) {
            if (source == null || !source.hasArrayElements() || source.getArraySize() != size) {
                return null;
            }
            return source.getArrayElement(index);
        }

        @Nullable Object value() {
            return value;
        }

        /**
         * @param index The index of an element
         * @return The value boxed of the element when it is a copy itself
         */
        @Nullable BoxedValue nested(int index) {
            @Nullable BoxedValue[] copies = nested;
            return copies == null || index >= copies.length ? null : copies[index];
        }

        /**
         * Snapshot an element that is a copy itself again, once it was brought up to date with its
         * Python value: a later {@code proceed()} passes that value again, which now holds what the
         * copy holds.
         *
         * @param index The index of the element
         * @param source The Python value of the element
         */
        void renewNested(int index, Value source) {
            @Nullable BoxedValue[] copies = nested;
            if (copies == null || index >= copies.length) {
                return;
            }
            BoxedValue inner = copies[index];
            if (inner != null) {
                copies[index] = of(inner.value, source);
            }
        }

        /**
         * @return Whether boxing copied the value into a new Java collection or array
         */
        boolean isCopy() {
            return elements != null;
        }

        /**
         * Bring the copy up to date with what the Python value it was boxed from holds now, in place.
         * An inner copy whose Python value is still an element, at any position, takes its changes in
         * place as well and stays, so an interceptor holding it ({@code rows[0]}) sees them after the
         * method appended to the row and reordered the rows.
         *
         * @param current The Python value boxed again
         * @param python The Python value
         * @return Whether the copy holds what the Python value holds
         */
        @SuppressWarnings("unchecked")
        boolean refresh(Object current, Value python) {
            Object copy = value;
            if (copy instanceof Collection<?> && current instanceof Collection<?> currentElements) {
                List<@Nullable Object> values = new ArrayList<>(currentElements);
                keepNestedCopies(values, python);
                Collection<@Nullable Object> target = (Collection<@Nullable Object>) copy;
                target.clear();
                target.addAll(values);
                return true;
            }
            if (copy == null || !copy.getClass().isArray() || current.getClass() != copy.getClass()
                || Array.getLength(current) != Array.getLength(copy)) {
                return false;
            }
            if (current instanceof Object[] array) {
                // the list writes through to the array
                keepNestedCopies(Arrays.asList(array), python);
            }
            for (int index = 0; index < Array.getLength(copy); index++) {
                Array.set(copy, index, Array.get(current, index));
            }
            return true;
        }

        private void keepNestedCopies(List<@Nullable Object> values, Value python) {
            @Nullable BoxedValue[] copies = nested;
            if (copies == null || !python.hasArrayElements() || python.getArraySize() != values.size()) {
                return;
            }
            // the indexes of the copies by the Python object each was boxed from (identity), wherever the
            // method moved it (rows.reverse()); one object may have been boxed into several copies ([row, row])
            Map<Value, List<Integer>> bySource = new HashMap<>();
            for (int c = 0; c < copies.length; c++) {
                BoxedValue inner = copies[c];
                if (inner != null && inner.source != null) {
                    bySource.computeIfAbsent(inner.source, ignored -> new ArrayList<>()).add(c);
                }
            }
            if (bySource.isEmpty()) {
                return;
            }
            boolean[] kept = new boolean[copies.length];
            Map<Value, Object> current = new HashMap<>();
            for (int i = 0; i < values.size(); i++) {
                Object fresh = values.get(i);
                if (fresh == null || !isCopyType(fresh)) {
                    continue;
                }
                Value element = python.getArrayElement(i);
                List<Integer> candidates = bySource.get(element);
                if (candidates != null) {
                    // the copy boxed at this position when the object is still there, else another of it
                    int chosen = candidates.contains(i) && !kept[i] ? i : -1;
                    for (int c = 0; chosen < 0 && c < candidates.size(); c++) {
                        chosen = kept[candidates.get(c)] ? -1 : candidates.get(c);
                    }
                    if (candidates.size() > 1) {
                        // taken before the refresh, which may change it in place
                        current.putIfAbsent(element, shallowCopy(fresh));
                    }
                    BoxedValue inner = chosen < 0 ? null : copies[chosen];
                    if (inner != null) {
                        kept[chosen] = true;
                        if (fresh != inner.value && inner.refresh(fresh, element)) {
                            values.set(i, inner.value);
                        }
                    }
                }
            }
            // a copy of an object the method left in the sequence fewer times ([row, row] to [[], row]) is no
            // longer an element, but an interceptor may hold it: it takes the object's changes too
            for (Map.Entry<Value, List<Integer>> entry : bySource.entrySet()) {
                Object fresh = current.get(entry.getKey());
                for (int c : entry.getValue()) {
                    BoxedValue inner = copies[c];
                    if (fresh != null && !kept[c] && inner != null) {
                        inner.refresh(shallowCopy(fresh), entry.getKey());
                    }
                }
            }
        }

        /**
         * A copy of a collection or array boxed again, for a refresh that changes it in place.
         */
        private static Object shallowCopy(Object value) {
            if (value instanceof Collection<?> collection) {
                return new ArrayList<>(collection);
            }
            // an array: cloned as its own type
            Object copy = elementsOfCopy(value);
            return copy != null ? copy : value;
        }

        /**
         * Whether a value is the boxed value, unchanged.
         *
         * @param current The value at the end of the chain
         * @return {@code true} when it is the boxed value and its elements are those it was boxed with
         */
        boolean isUnchanged(@Nullable Object current) {
            if (current != value) {
                return false;
            }
            Object boxedElements = elements;
            if (boxedElements instanceof Object[] snapshot) {
                if (current instanceof Collection<?> collection) {
                    return sameElements(collection, snapshot);
                }
                if (current instanceof Object[] array) {
                    return sameElements(Arrays.asList(array), snapshot);
                }
            }
            // not a copy, or a primitive array: its elements are values, compared as such
            return boxedElements == null || Objects.deepEquals(current, boxedElements);
        }

        /**
         * Whether an element of the boxed array is the one it was boxed with, unchanged.
         *
         * @param index The index of the element
         * @param current The element at the end of the chain
         * @return {@code true} when it is
         */
        boolean isElementUnchanged(int index, @Nullable Object current) {
            Object boxedElements = elements;
            if (boxedElements instanceof Object[] snapshot) {
                return current == snapshot[index] && isNestedUnchanged(index, current);
            }
            // a primitive array: its elements are values
            return boxedElements != null && Objects.equals(Array.get(boxedElements, index), current);
        }

        private boolean sameElements(Collection<?> current, @Nullable Object[] snapshot) {
            if (current.size() != snapshot.length) {
                return false;
            }
            int i = 0;
            for (Object element : current) {
                if (element != snapshot[i] || !isNestedUnchanged(i, element)) {
                    return false;
                }
                i++;
            }
            return true;
        }

        private boolean isNestedUnchanged(int index, @Nullable Object element) {
            @Nullable BoxedValue[] copies = nested;
            BoxedValue copy = copies == null ? null : copies[index];
            return copy == null || copy.isUnchanged(element);
        }
    }

    /**
     * The argument of the elements of a varargs array.
     */
    private static Argument<?> componentArgument(Argument<?> varargs) {
        Class<?> componentType = varargs.getType().getComponentType();
        return varargs.getFirstTypeVariable().orElseGet(() -> Argument.of(componentType));
    }

    private Object[] fromPolyglotArray(Value[] in, Argument<?>[] arguments) {
        if (packsVarargs(in, arguments)) {
            // Python passes the elements of a Java varargs parameter as separate positional
            // arguments (send_books(book1, book2)); collect the trailing values into the array.
            int fixed = arguments.length - 1;
            Object[] out = new Object[arguments.length];
            for (int i = 0; i < fixed; i++) {
                out[i] = box(arguments[i], in[i]);
            }
            Argument<?> varargs = arguments[fixed];
            Argument<?> componentArgument = componentArgument(varargs);
            Object array = Array.newInstance(varargs.getType().getComponentType(), in.length - fixed);
            for (int i = fixed; i < in.length; i++) {
                Array.set(array, i - fixed, box(componentArgument, in[i]));
            }
            out[fixed] = array;
            return out;
        }
        Object[] out = new Object[in.length];
        for (int i = 0; i < in.length; i++) {
            Value arg = in[i];
            Argument<?> argType = arguments[i];
            out[i] = box(argType, arg);
        }
        return out;
    }

    /**
     * Whether the Python arguments must be packed into the trailing array parameter of the method:
     * the arity differs, or it matches but the last value is neither an array nor {@code None}.
     */
    private static boolean packsVarargs(Value[] in, Argument<?>[] arguments) {
        if (!acceptsVarargs(arguments, in.length)) {
            return false;
        }
        if (in.length != arguments.length) {
            return true;
        }
        Value last = in[in.length - 1];
        return !last.isNull() && !last.hasArrayElements() && !last.hasBufferElements();
    }

    /**
     * Whether a method whose last parameter is an array accepts the given number of positional arguments as varargs.
     */
    private static boolean acceptsVarargs(Argument<?>[] arguments, int arity) {
        return arguments.length > 0
            && arguments[arguments.length - 1].getType().isArray()
            && arity >= arguments.length - 1;
    }

    private static <T> RuntimeProxyDefinition.@Nullable InterceptedMethod<T> findVarargsMethod(
        List<RuntimeProxyDefinition.InterceptedMethod<T>> methods,
        int arity
    ) {
        for (RuntimeProxyDefinition.InterceptedMethod<T> method : methods) {
            if (acceptsVarargs(method.executableMethod().getArguments(), arity)) {
                return method;
            }
        }
        return null;
    }

    private interface MethodSelector<T> {
        RuntimeProxyDefinition.InterceptedMethod<T> find(Value[] args);
    }

    /**
     * Resolves the target bean of a proxy-target proxy and, the first time a target is seen, makes its
     * intercepted methods dispatch through the interceptor chain when the bean calls them on {@code self}:
     * a Java bean is its own proxy, so {@code this.method()} from inside the bean runs the interceptor
     * chain, and a Python bean behind the scoped proxy gets the same semantics from instance attributes
     * installed on the target. Each attribute calls an override created for that target, so the chain
     * runs on the object that made the call (a prototype or thread-local scope hands out several
     * targets), and the override binds the class function to the target, so the attributes are never
     * re-entered. The last bound target is remembered so the resolution of a singleton costs one
     * identity check; a scope that hands out a new target binds it again.
     *
     * @param <T> The bean type
     */
    private final class SelfInvocationBinder<T> implements Supplier<T> {
        private final RuntimeProxyDefinition<T> proxyDefinition;
        private final Value pythonClass;
        /**
         * The target, when the caller resolved it up front. A pooled bean does, because it is
         * prototype scoped and has one target in every context.
         */
        @Nullable
        private final T resolvedTarget;
        private final List<InterceptedFunction<T>> interceptedFunctions = new ArrayList<>();
        private final AtomicReference<WeakReference<Object>> boundTarget = new AtomicReference<>(new WeakReference<>(null));

        SelfInvocationBinder(RuntimeProxyDefinition<T> proxyDefinition, Value pythonClass, @Nullable T resolvedTarget) {
            this.proxyDefinition = proxyDefinition;
            this.pythonClass = pythonClass;
            this.resolvedTarget = resolvedTarget;
        }

        void interceptedMethodAdded(String methodName, MethodSelector<T> methodSelector, Value originalFunction, boolean coroutineFunction, boolean asyncGeneratorFunction) {
            interceptedFunctions.add(new InterceptedFunction<>(methodName, methodSelector, originalFunction, coroutineFunction, asyncGeneratorFunction));
        }

        @Override
        public T get() {
            T target = resolvedTarget != null ? resolvedTarget : proxyDefinition.targetBean();
            if (!interceptedFunctions.isEmpty() && !isBound(target)) {
                synchronized (boundTarget) {
                    if (!isBound(target)) {
                        bind(target);
                        boundTarget.set(new WeakReference<>(target));
                    }
                }
            }
            return target;
        }

        private boolean isBound(T target) {
            WeakReference<Object> bound = boundTarget.get();
            return bound != null && bound.get() == target;
        }

        private void bind(T target) {
            String[] names = new String[interceptedFunctions.size()];
            Object[] overrides = new Object[names.length];
            for (int i = 0; i < names.length; i++) {
                InterceptedFunction<T> function = interceptedFunctions.get(i);
                names[i] = function.methodName();
                overrides[i] = proxiedFunction(
                    false,
                    true,
                    pythonClass,
                    null,
                    target,
                    null,
                    function.methodSelector(),
                    function.originalFunction(),
                    function.coroutineFunction(),
                    function.asyncGeneratorFunction()
                );
            }
            Value targetValue = asValue(target);
            PythonContextRuntime.helper(targetValue.getContext(), BIND_SELF_INVOCATIONS).execute(targetValue, names, overrides);
        }
    }

    private record InterceptedFunction<T>(
        String methodName,
        MethodSelector<T> methodSelector,
        Value originalFunction,
        boolean coroutineFunction,
        boolean asyncGeneratorFunction
    ) {
    }

    private static final class SimpleMethodSelector<T> implements MethodSelector<T> {
        private final String methodName;
        private final List<RuntimeProxyDefinition.InterceptedMethod<T>> methods;

        SimpleMethodSelector(String methodName, List<RuntimeProxyDefinition.InterceptedMethod<T>> methods) {
            this.methodName = methodName;
            this.methods = methods;
        }

        @Override
        public RuntimeProxyDefinition.InterceptedMethod<T> find(Value[] args) {
            for (RuntimeProxyDefinition.InterceptedMethod<T> method : methods) {
                if (method.executableMethod().getArguments().length == args.length) {
                    return method;
                }
            }
            RuntimeProxyDefinition.InterceptedMethod<T> varargsMethod = findVarargsMethod(methods, args.length);
            if (varargsMethod != null) {
                return varargsMethod;
            }
            throw new IllegalArgumentException("No overload found for method " + methodName + " with " + args.length + " arguments");
        }
    }

    private static final class OverloadedMethodSelector<T> implements MethodSelector<T> {
        private final String methodName;
        private final List<RuntimeProxyDefinition.InterceptedMethod<T>> methods;
        private final Map<Integer, List<RuntimeProxyDefinition.InterceptedMethod<T>>> overloadedMethodsByArity;

        OverloadedMethodSelector(
            String methodName,
            List<RuntimeProxyDefinition.InterceptedMethod<T>> methods,
            Map<Integer, List<RuntimeProxyDefinition.InterceptedMethod<T>>> overloadedMethodsByArity
        ) {
            this.methodName = methodName;
            this.methods = methods;
            this.overloadedMethodsByArity = overloadedMethodsByArity;
        }

        @Override
        public RuntimeProxyDefinition.InterceptedMethod<T> find(Value[] args) {
            int arity = args.length;
            List<RuntimeProxyDefinition.InterceptedMethod<T>> arityMatches = overloadedMethodsByArity.get(arity);
            if (arityMatches == null) {
                for (RuntimeProxyDefinition.InterceptedMethod<T> method : methods) {
                    if (method.executableMethod().getArguments().length == arity) {
                        return method;
                    }
                }
                RuntimeProxyDefinition.InterceptedMethod<T> varargsMethod = findVarargsMethod(methods, arity);
                if (varargsMethod != null) {
                    return varargsMethod;
                }
                throw new IllegalArgumentException("No overload found for method " + methodName + " with " + arity + " arguments");
            }

            // Only duplicate-arity overload groups need argument-aware selection. Other method
            // groups use SimpleMethodSelector and keep the old declaration-order arity scan.
            RuntimeProxyDefinition.InterceptedMethod<T> bestMatch = null;
            for (RuntimeProxyDefinition.InterceptedMethod<T> method : arityMatches) {
                Argument<?>[] arguments = method.executableMethod().getArguments();
                if (!argumentsMatch(arguments, args)) {
                    continue;
                }
                if (bestMatch == null) {
                    bestMatch = method;
                    continue;
                }
                if (isMoreSpecific(method.executableMethod(), bestMatch.executableMethod())) {
                    bestMatch = method;
                }
            }
            if (bestMatch != null) {
                return bestMatch;
            }
            return arityMatches.get(0);
        }
    }
}
