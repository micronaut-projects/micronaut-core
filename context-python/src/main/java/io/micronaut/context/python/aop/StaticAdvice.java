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
package io.micronaut.context.python.aop;

import io.micronaut.aop.Adapter;
import io.micronaut.aop.Interceptor;
import io.micronaut.aop.chain.MethodInterceptorChain;
import io.micronaut.aop.runtime.RuntimeProxyDefinition;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.ExecutableMethod;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The interceptor chains of the compiled methods of a Python bean's proxy. A compiled method of
 * the generated class runs its body as Java; when the bean is advised, the proxy the context hands
 * out binds this advice, and the method runs its interceptors in Java before the body, the way a
 * proxy compiled for a Java bean does. The chain ends on the target bean, whose own generated
 * class runs the body; the target binds no advice, so the body runs once. The abstract methods
 * of an introduction run the introduction's interceptors alone, on the proxy itself.
 *
 * @param <T> The bean type
 * @since 5.3.0
 */
@Experimental
@Internal
public final class StaticAdvice<T> {
    private final Map<String, List<PreparedInterceptedMethod<T>>> interceptedByName = new LinkedHashMap<>();
    private final Map<String, List<PreparedExecutableMethod<T>>> executableByName = new LinkedHashMap<>();
    private final RuntimeProxyDefinition<T> proxyDefinition;
    private final Supplier<T> target;
    private final boolean introduction;

    /**
     * @param proxyDefinition The proxy definition: the intercepted methods and their interceptors
     * @param target          The target bean of the proxy
     */
    public StaticAdvice(RuntimeProxyDefinition<T> proxyDefinition, Supplier<T> target) {
        this(proxyDefinition, proxyDefinition.interceptedMethods(), target, false);
    }

    /**
     * @param proxyDefinition    The proxy definition
     * @param interceptedMethods The intercepted methods and their interceptors, as the proxy runs them
     * @param target             The target bean of the proxy
     * @param introduction       Whether the target is the introduction proxy itself, which only its
     *                           introduction interceptors answer
     */
    @SuppressWarnings("unchecked")
    private StaticAdvice(RuntimeProxyDefinition<T> proxyDefinition, List<RuntimeProxyDefinition.InterceptedMethod<T>> interceptedMethods, Supplier<T> target, boolean introduction) {
        this.proxyDefinition = proxyDefinition;
        this.target = target;
        this.introduction = introduction;
        for (RuntimeProxyDefinition.InterceptedMethod<T> interceptedMethod : interceptedMethods) {
            ExecutableMethod<T, Object> executableMethod = interceptedMethod.executableMethod();
            String[] declaredTypes = normalizedParameterTypes(executableMethod.getArguments());
            interceptedByName.computeIfAbsent(executableMethod.getMethodName(), ignored -> new ArrayList<>())
                .add(new PreparedInterceptedMethod<>(executableMethod, declaredTypes, interceptedMethod.interceptors()));
        }
        for (ExecutableMethod<T, ?> executableMethod : proxyDefinition.proxyBeanDefinition().getExecutableMethods()) {
            ExecutableMethod<T, Object> typedMethod = (ExecutableMethod<T, Object>) executableMethod;
            executableByName.computeIfAbsent(executableMethod.getMethodName(), ignored -> new ArrayList<>())
                .add(new PreparedExecutableMethod<>(typedMethod, normalizedParameterTypes(typedMethod.getArguments())));
        }
    }

    /**
     * The advice of an introduction proxy: the target is the proxy itself, so only an abstract
     * method its introduction interceptors answer runs through the advice.
     *
     * @param proxyDefinition    The proxy definition
     * @param interceptedMethods The intercepted methods and their interceptors, as the proxy runs them
     * @param proxy              The introduction proxy
     * @param <T>                The bean type
     * @return The advice
     */
    public static <T> StaticAdvice<T> introduction(RuntimeProxyDefinition<T> proxyDefinition, List<RuntimeProxyDefinition.InterceptedMethod<T>> interceptedMethods, Supplier<T> proxy) {
        return new StaticAdvice<>(proxyDefinition, interceptedMethods, proxy, true);
    }

    /**
     * Runs a compiled method through its interceptors: the chain ends by calling the method on
     * the target bean, which runs the compiled body.
     *
     * @param methodName     The method
     * @param parameterTypes The names of the parameter types of the generated method, which pick its
     *                       executable method among overloads
     * @param arguments      The arguments of the call
     * @return The result of the chain
     */
    @SuppressWarnings("unchecked")
    public @Nullable Object proceed(String methodName, String[] parameterTypes, Object[] arguments) {
        T targetBean = target.get();
        PreparedInterceptedMethod<T> intercepted = select(interceptedByName.get(methodName), methodName, parameterTypes);
        if (intercepted == null) {
            if (introduction) {
                throw selfCall(methodName, "no introduction interceptor answers it");
            }
            // the registry resolved no interceptor for the method: the body runs on the target as it would through the bridge
            ExecutableMethod<T, Object> executableMethod = executableMethod(methodName, parameterTypes);
            return executableMethod.invoke(targetBean, arguments);
        }
        PreparedChain<T> prepared = intercepted.preparedChain(introduction, this::selfCall);
        return new MethodInterceptorChain<>(prepared.chain(), targetBean, intercepted.method(), arguments).proceed();
    }

    /**
     * The target of an introduction is the proxy itself: a call the introduction does not answer
     * would enter the proxy's own method again, until the stack overflows.
     */
    private IllegalStateException selfCall(String methodName, String why) {
        return new IllegalStateException("The method [" + methodName + "] of the introduction "
            + proxyDefinition.proxyBeanDefinition().getBeanType().getName()
            + " cannot run through its compiled advice: " + why + ", and the target of an introduction is the proxy itself");
    }

    /**
     * Converts what an interceptor chain returned to the return type of the generated method, as
     * the bridge converts the value of a Python call: a number to a primitive or its box only when
     * it fits exactly, a {@code str} of one character to a {@code char}, {@code None} to no primitive.
     *
     * @param value      What the chain returned
     * @param returnType The name of the return type of the generated method
     * @return The value, of the return type when it is a primitive or its box
     * @throws NullPointerException When the value is {@code null} and the return type is a primitive
     * @throws ClassCastException   When the value does not convert to the return type
     */
    public static @Nullable Object result(@Nullable Object value, String returnType) {
        boolean primitive = switch (returnType) {
            case "boolean", "byte", "short", "int", "long", "float", "double", "char" -> true;
            default -> false;
        };
        if (value == null) {
            if (primitive) {
                throw new NullPointerException("Cannot convert null value to Java type '" + returnType + "'");
            }
            return null;
        }
        return switch (returnType) {
            case "boolean", "java.lang.Boolean" -> {
                if (value instanceof Boolean) {
                    yield value;
                }
                throw lossy(value, returnType);
            }
            case "byte", "java.lang.Byte" -> (byte) integral(value, Byte.MIN_VALUE, Byte.MAX_VALUE, returnType);
            case "short", "java.lang.Short" -> (short) integral(value, Short.MIN_VALUE, Short.MAX_VALUE, returnType);
            case "int", "java.lang.Integer" -> (int) integral(value, Integer.MIN_VALUE, Integer.MAX_VALUE, returnType);
            case "long", "java.lang.Long" -> integral(value, Long.MIN_VALUE, Long.MAX_VALUE, returnType);
            case "char", "java.lang.Character" -> {
                if (value instanceof Character) {
                    yield value;
                }
                if (value instanceof String string && string.length() == 1) {
                    yield string.charAt(0);
                }
                throw lossy(value, returnType);
            }
            case "double", "java.lang.Double" -> floating(value, returnType);
            case "float", "java.lang.Float" -> {
                double d = floating(value, returnType);
                if ((float) d != d && !Double.isNaN(d)) {
                    throw lossy(value, returnType);
                }
                yield (float) d;
            }
            default -> value;
        };
    }

    private static long integral(Object value, long min, long max, String type) {
        long result;
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            result = ((Number) value).longValue();
        } else if (value instanceof java.math.BigInteger big && big.bitLength() < Long.SIZE) {
            result = big.longValue();
        } else if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            // the cast saturates: 2^63 and above become Long.MAX_VALUE, which compares equal to 2^63 as a double
            if (!(d >= -0x1p63 && d < 0x1p63)) {
                throw lossy(value, type);
            }
            result = (long) d;
            if (result != d || (d == 0 && 1 / d < 0)) {
                throw lossy(value, type);
            }
        } else {
            throw lossy(value, type);
        }
        if (result < min || result > max) {
            throw lossy(value, type);
        }
        return result;
    }

    private static double floating(Object value, String type) {
        if (value instanceof Double || value instanceof Float) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            long l = ((Number) value).longValue();
            double d = l;
            // Long.MAX_VALUE rounds up to 2^63, which the saturating cast maps back onto Long.MAX_VALUE
            if (d >= 0x1p63 || (long) d != l) {
                throw lossy(value, type);
            }
            return d;
        }
        throw lossy(value, type);
    }

    private static ClassCastException lossy(Object value, String type) {
        return new ClassCastException("Cannot convert '" + value + "' (" + value.getClass().getName() + ") to Java type '" + type + "' without loss");
    }

    private ExecutableMethod<T, Object> executableMethod(String methodName, String[] parameterTypes) {
        List<PreparedExecutableMethod<T>> candidates = executableByName.get(methodName);
        PreparedExecutableMethod<T> match = candidates == null
            ? null
            : selectBy(candidates, PreparedExecutableMethod::declaredParameterTypes, methodName, parameterTypes);
        if (match == null) {
            throw new IllegalStateException("No executable method [" + methodName + "] with parameters " + Arrays.toString(parameterTypes) + " on " + proxyDefinition.proxyBeanDefinition().getBeanType().getName());
        }
        return match.method();
    }

    private static <T> @Nullable PreparedInterceptedMethod<T> select(@Nullable List<PreparedInterceptedMethod<T>> candidates, String methodName, String[] parameterTypes) {
        return candidates == null ? null : selectBy(candidates, PreparedInterceptedMethod::declaredParameterTypes, methodName, parameterTypes);
    }

    /**
     * The candidate declaring the parameter types of the generated method, the one whose body was
     * entered; when none spells them the same way, the only one of the same arity.
     *
     * @throws IllegalStateException When none spells them the same way and several have the same
     *                               arity, so that picking one could run the wrong overload
     */
    private static <M> @Nullable M selectBy(List<M> candidates, Function<M, String[]> parameterTypesOf, String methodName, String[] parameterTypes) {
        M sameArity = null;
        int sameArityCount = 0;
        for (M candidate : candidates) {
            String[] declared = parameterTypesOf.apply(candidate);
            if (declared.length != parameterTypes.length) {
                continue;
            }
            if (declares(declared, parameterTypes)) {
                return candidate;
            }
            sameArity = candidate;
            sameArityCount++;
        }
        if (sameArityCount > 1) {
            throw new IllegalStateException("No overload of the method [" + methodName + "] declares the parameter types "
                + Arrays.toString(parameterTypes) + ", and " + sameArityCount + " take as many parameters: the one the compiled body belongs to is ambiguous");
        }
        return sameArity;
    }

    private static boolean declares(String[] declaredTypes, String[] parameterTypes) {
        for (int i = 0; i < declaredTypes.length; i++) {
            String expected = parameterTypes[i];
            String normalizedExpected = expected.indexOf('$') >= 0 ? expected.replace('$', '.') : expected;
            if (!declaredTypes[i].equals(normalizedExpected)) {
                return false;
            }
        }
        return true;
    }

    private static String[] normalizedParameterTypes(Argument<?>[] arguments) {
        String[] types = new String[arguments.length];
        for (int i = 0; i < arguments.length; i++) {
            types[i] = typeName(arguments[i].getType());
        }
        return types;
    }

    private static String typeName(Class<?> type) {
        String name = type.getTypeName();
        return name.indexOf('$') >= 0 ? name.replace('$', '.') : name;
    }

    private static final class PreparedInterceptedMethod<T> {
        private final ExecutableMethod<T, Object> method;
        private final String[] declaredParameterTypes;
        private final Interceptor<T, Object>[] rawInterceptors;
        // prepared on the first call: racing calls prepare equal chains, and either may be kept
        private final AtomicReference<@Nullable PreparedChain<T>> prepared = new AtomicReference<>();

        PreparedInterceptedMethod(
            ExecutableMethod<T, Object> method,
            String[] declaredParameterTypes,
            Interceptor<T, Object>[] rawInterceptors
        ) {
            this.method = method;
            this.declaredParameterTypes = declaredParameterTypes;
            this.rawInterceptors = rawInterceptors;
        }

        ExecutableMethod<T, Object> method() {
            return method;
        }

        String[] declaredParameterTypes() {
            return declaredParameterTypes;
        }

        @SuppressWarnings("unchecked")
        PreparedChain<T> preparedChain(boolean introduction, java.util.function.BiFunction<String, String, IllegalStateException> onConcreteIntroduction) {
            PreparedChain<T> cached = prepared.get();
            if (cached != null) {
                return cached;
            }
            boolean abstractMethod = method.isAbstract();
            if (!abstractMethod && introduction) {
                throw onConcreteIntroduction.apply(method.getMethodName(), "it is not abstract, so its chain would end on the proxy");
            }
            Interceptor<T, Object>[] chain;
            if (abstractMethod) {
                chain = method.hasStereotype(Adapter.class) && rawInterceptors.length > 1
                    ? Arrays.copyOfRange(rawInterceptors, rawInterceptors.length - 1, rawInterceptors.length)
                    : rawInterceptors;
            } else {
                chain = Arrays.copyOf(rawInterceptors, rawInterceptors.length + 1, Interceptor[].class);
                chain[rawInterceptors.length] = context -> method.invoke(context.getTarget(), context.getParameterValues());
            }
            cached = new PreparedChain<>(chain);
            prepared.set(cached);
            return cached;
        }
    }

    /**
     * The interceptors a method's calls run through, compared by identity.
     * <p>
     * A class rather than a record: a record's {@code equals} would compare the array by
     * reference while reading as value-based (java:S6218).
     *
     * @param <T> The type of the advised bean
     */
    @SuppressWarnings("java:S6206")
    private static final class PreparedChain<T> {
        private final Interceptor<T, Object>[] chain;

        PreparedChain(Interceptor<T, Object>[] chain) {
            this.chain = chain;
        }

        Interceptor<T, Object>[] chain() {
            return chain;
        }
    }

    /**
     * An executable method and the names of its parameter types, compared by identity.
     * <p>
     * A class rather than a record, for the same reason as {@link PreparedChain}.
     *
     * @param <T> The type of the advised bean
     */
    @SuppressWarnings("java:S6206")
    private static final class PreparedExecutableMethod<T> {
        private final ExecutableMethod<T, Object> method;
        private final String[] declaredParameterTypes;

        PreparedExecutableMethod(ExecutableMethod<T, Object> method, String[] declaredParameterTypes) {
            this.method = method;
            this.declaredParameterTypes = declaredParameterTypes;
        }

        ExecutableMethod<T, Object> method() {
            return method;
        }

        String[] declaredParameterTypes() {
            return declaredParameterTypes;
        }
    }
}
