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

import io.micronaut.aop.Interceptor;
import io.micronaut.aop.InterceptorKind;
import io.micronaut.aop.InvocationContext;
import io.micronaut.aop.internal.InterceptorBindings;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.MutableArgumentValue;
import io.micronaut.core.util.CollectionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Abstract interceptor chain implementation.
 *
 * @param <B> The bean type
 * @param <R> The return type
 * @author graemerocher
 * @since 3.0.0
 */
@Internal
abstract class AbstractInterceptorChain<B, R> implements InvocationContext<B, R> {
    /**
     * Used by subclasses!
     */
    protected static final Logger LOG = LoggerFactory.getLogger(InterceptorChain.class);

    protected final Interceptor<B, R>[] interceptors;
    protected final @Nullable Object[] originalParameters;
    protected final int interceptorCount;
    @Nullable
    protected volatile MutableConvertibleValues<Object> attributes;
    protected int index = 0;
    @Nullable
    protected volatile Map<String, MutableArgumentValue<?>> parameters;

    AbstractInterceptorChain(Interceptor<B, R>[] interceptors, @Nullable Object... originalParameters) {
        this.interceptors = interceptors;
        this.interceptorCount = interceptors.length;
        this.originalParameters = originalParameters;
    }

    @Override
    @Nullable
    public Object[] getParameterValues() {
        return originalParameters;
    }

    @Override
    public MutableConvertibleValues<Object> getAttributes() {
        MutableConvertibleValues<Object> localAttributes = this.attributes;
        if (localAttributes == null) {
            synchronized (this) { // double check
                localAttributes = this.attributes;
                if (localAttributes == null) {
                    localAttributes = MutableConvertibleValues.of(new ConcurrentHashMap<>(5));
                    this.attributes = localAttributes;
                }
            }
        }
        return localAttributes;
    }

    @Override
    public Map<String, MutableArgumentValue<?>> getParameters() {
        Map<String, MutableArgumentValue<?>> localParameters = this.parameters;
        if (localParameters == null) {
            Argument<?>[] arguments = getArguments();
            if (arguments.length == 0) {
                localParameters = Collections.emptyMap();
                this.parameters = localParameters;
                return localParameters;
            }
            synchronized (this) { // double check
                localParameters = this.parameters;
                if (localParameters == null) {
                    localParameters = CollectionUtils.newLinkedHashMap(arguments.length);
                    for (int i = 0; i < arguments.length; i++) {
                        Argument<?> argument = arguments[i];
                        localParameters.put(argument.getName(), new ParameterArgumentValue<>(argument, i));
                    }
                    localParameters = Collections.unmodifiableMap(localParameters);
                    this.parameters = localParameters;
                }
            }
        }
        return localParameters;
    }

    @Override
    @Nullable
    public R proceed(Interceptor from) throws RuntimeException {
        for (int i = 0; i < interceptors.length; i++) {
            Interceptor<B, R> interceptor = interceptors[i];
            if (interceptor == from) {
                index = i + 1;
                return proceed();

            }
        }
        throw new IllegalArgumentException("Argument [" + from + "] is not within the interceptor chain");
    }

    /**
     * Resolve interceptor binding for the given annotation metadata and kind.
     *
     * @param annotationMetadata The annotation metadata
     * @param kind The kind
     * @return The binding
     * @since 3.3.0
     */
    static Collection<AnnotationValue<?>> resolveInterceptorValues(AnnotationMetadata annotationMetadata, InterceptorKind kind) {
        return InterceptorBindings.resolveInterceptorValues(annotationMetadata, kind);
    }

    private final class ParameterArgumentValue<T> implements MutableArgumentValue<T> {
        private final Argument<T> argument;
        private final int finalIndex;

        private ParameterArgumentValue(Argument<T> argument, int finalIndex) {
            this.argument = argument;
            this.finalIndex = finalIndex;
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return argument.getAnnotationMetadata();
        }

        @Override
        public Optional<Argument<?>> getFirstTypeVariable() {
            return argument.getFirstTypeVariable();
        }

        @Override
        public Argument<?>[] getTypeParameters() {
            return argument.getTypeParameters();
        }

        @Override
        public Map<String, Argument<?>> getTypeVariables() {
            return argument.getTypeVariables();
        }

        @Override
        public String getName() {
            return argument.getName();
        }

        @Override
        public Class<T> getType() {
            return argument.getType();
        }

        @Override
        public boolean equalsType(@Nullable Argument<?> other) {
            return argument.equalsType(other);
        }

        @Override
        public int typeHashCode() {
            return argument.typeHashCode();
        }

        @Override
        @Nullable
        @SuppressWarnings("unchecked")
        public T getValue() {
            return (T) originalParameters[finalIndex];
        }

        @Override
        public void setValue(@Nullable Object value) {
            originalParameters[finalIndex] = value;
        }
    }
}
