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
package io.micronaut.core.beans;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.exceptions.IntrospectionException;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionError;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.core.util.ObjectUtils;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Default implementation of the {@link BeanWrapper} interface.
 *
 * @param <T> The bean type
 * @author graemerocher
 * @since 1.1
 */
@Internal
final class DefaultBeanWrapper<T> implements BeanWrapper<T> {

    private final T bean;
    private final BeanIntrospection<T> introspection;

    /**
     * Default constructor.
     * @param bean The bean.
     * @param introspection The introspection.
     */
    DefaultBeanWrapper(T bean, BeanIntrospection<T> introspection) {
        ArgumentUtils.requireNonNull("bean", bean);
        ArgumentUtils.requireNonNull("introspection", introspection);
        this.bean = bean;
        this.introspection = introspection;
    }

    @Override
    public BeanIntrospection<T> getIntrospection() {
        return introspection;
    }

    @Override
    public T getBean() {
        return bean;
    }

    @Override
    public <P> Optional<P> getProperty(String name, Class<P> type) {
        ArgumentUtils.requireNonNull("name", name);
        ArgumentUtils.requireNonNull("type", type);
        BeanProperty<T, Object> property = introspection.getProperty(name).orElse(null);
        return property != null ? property.get(bean, type) : Optional.empty();
    }

    @Override
    public <P> Optional<P> getProperty(String name, Argument<P> type) {
        ArgumentUtils.requireNonNull("name", name);
        ArgumentUtils.requireNonNull("type", type);
        BeanProperty<T, Object> property = introspection.getProperty(name).orElse(null);
        return property != null ? property.get(bean, type) : Optional.empty();
    }

    @Override
    public <P> Optional<P> getProperty(String name, ArgumentConversionContext<P> context) {
        ArgumentUtils.requireNonNull("name", name);
        ArgumentUtils.requireNonNull("context", context);
        BeanProperty<T, Object> property = introspection.getProperty(name).orElse(null);
        return property != null ? property.get(bean, context) : Optional.empty();
    }

    @Override
    public <P> P getRequiredProperty(String name, Class<P> type) {
        ArgumentUtils.requireNonNull("name", name);
        ArgumentUtils.requireNonNull("type", type);
        BeanProperty<T, Object> property = introspection.getProperty(name)
            .orElseThrow(() -> new IntrospectionException("No property found for name: " + name));
        Object value = property.get(bean);
        if (value != null) {
            Class<?> targetType = type.isPrimitive() ? ReflectionUtils.getWrapperType(type) : type;
            if (targetType == Object.class || (targetType.isInstance(value) && !(value instanceof Iterable) && !(value instanceof Map))) {
                //noinspection unchecked
                return (P) value;
            }
        }
        Argument<P> argument = Argument.of(type);
        ArgumentConversionContext<P> context = ConversionContext.of(argument);
        P converted = ConversionService.SHARED.convert(value, context).orElse(null);
        if (converted != null) {
            return converted;
        }
        ConversionError conversionError = context.getLastError().orElseGet(() -> new ConversionError() {
            @Override
            public Exception getCause() {
                return new IntrospectionException("Property of type [" + property.getType() + "] cannot be converted to type: " + argument.getType());
            }

            @Override
            public Optional<Object> getOriginalValue() {
                return Optional.ofNullable(value);
            }
        });
        throw new ConversionErrorException(argument, conversionError);
    }

    @Override
    public BeanWrapper<T> setProperty(String name, @Nullable Object value) {
        ArgumentUtils.requireNonNull("name", name);
        BeanProperty<T, Object> property = introspection.getProperty(name).orElse(null);
        if (property != null) {
            property.convertAndSet(bean, value);
        }
        return this;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        DefaultBeanWrapper<?> that = (DefaultBeanWrapper<?>) o;
        return Objects.equals(bean, that.bean) &&
                Objects.equals(introspection, that.introspection);
    }

    @Override
    public int hashCode() {
        return ObjectUtils.hash(bean, introspection);
    }
}
