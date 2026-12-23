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
package io.micronaut.inject.qualifiers;

import io.micronaut.context.Qualifier;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.reflect.GenericTypeUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanType;
import org.slf4j.Logger;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A {@link Qualifier} that qualifies beans by generic type arguments.
 *
 * @param <T> The type
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
public final class TypeArgumentQualifier<T> extends FilteringQualifier<T> {

    private static final Logger LOG = ClassUtils.getLogger(TypeArgumentQualifier.class);
    private final Class<?>[] typeArguments;

    /**
     * @param typeArguments The type arguments
     */
    TypeArgumentQualifier(Class<?>... typeArguments) {
        this.typeArguments = typeArguments;
    }

    @Override
    public boolean doesQualify(Class<T> beanType, BeanType<T> candidate) {
        if (candidate instanceof BeanDefinition<?> definition) {
            List<Argument<?>> arguments = definition.getTypeArguments(beanType);
            boolean result = areArgumentsCompatible(this.typeArguments, arguments);
            if (LOG.isTraceEnabled() && !result) {
                LOG.trace("Bean type {} is not compatible with candidate generic types [{}] of candidate {}", beanType, CollectionUtils.toString(arguments), candidate);
            }
            return result;
        }
        Class<?>[] classes = GenericTypeUtils.resolveTypeArguments(candidate.getBeanType(), beanType);
        boolean result = areTypesCompatible(this.typeArguments, classes);
        if (LOG.isTraceEnabled() && !result) {
            LOG.trace("Bean type {} is not compatible with candidate generic types [{}] of candidate {}", beanType, Arrays.toString(classes), candidate);
        }
        return result;
    }

    /**
     * @return The type arguments
     */
    public Class<?>[] getTypeArguments() {
        return typeArguments;
    }

    private static boolean areArgumentsCompatible(Class<?>[] typeArguments, List<Argument<?>> arguments) {
        int size = arguments.size();
        if (size == 0) {
            return true;
        }
        if (size != typeArguments.length) {
            return false;
        }
        for (int i = 0; i < size; i++) {
            Class<?> left = arguments.get(i).getType();
            Class<?> right = typeArguments[i];
            if (right == Object.class) {
                continue;
            }
            if (left != right && !left.isAssignableFrom(right)) {
                return false;
            }
        }
        return true;
    }

    private static boolean areTypesCompatible(Class<?>[] typeArguments, Class<?>[] classes) {
        int size = classes.length;
        if (size == 0) {
            return true;
        }
        if (size != typeArguments.length) {
            return false;
        }
        for (int i = 0; i < size; i++) {
            Class<?> left = classes[i];
            Class<?> right = typeArguments[i];
            if (right == Object.class) {
                continue;
            }
            if (left != right && !left.isAssignableFrom(right)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Are the given types compatible.
     *
     * <p>A candidate that answers no type argument matches any parameterization: it is raw, which is the
     * equivalent of using {@link Object}. The rule holds every bean whose parameterization is not knowable,
     * not only one that has none:</p>
     *
     * <ul>
     *   <li>a {@link BeanDefinition} that records no argument for this type;</li>
     *   <li>an open generic - {@code class OpenRepo<T> implements Repo<T>} - whose argument is bound at the
     *   injection point rather than by the bean;</li>
     *   <li>a {@link io.micronaut.inject.BeanType} that is not a {@link BeanDefinition} and whose class
     *   implements the type raw.</li>
     * </ul>
     *
     * <p>What the rule must no longer hold is a bean whose parameterization simply failed to resolve. That is
     * fixed at the resolution instead, by
     * {@link io.micronaut.core.reflect.GenericTypeUtils#resolveTypeArguments(Class, Class)}.</p>
     *
     * @param typeArguments The type arguments
     * @param classes       The classes to check for alignments
     * @return True if they are
     */
    public static boolean areTypesCompatible(Class<?>[] typeArguments, List<Class<?>> classes) {
        if (classes.isEmpty()) {
            return true;
        } else {
            if (classes.size() != typeArguments.length) {
                return false;
            } else {
                for (int i = 0; i < classes.size(); i++) {
                    Class<?> left = classes.get(i);
                    Class<?> right = typeArguments[i];
                    if (right == Object.class) {
                        continue;
                    }
                    if (left != right && !left.isAssignableFrom(right)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }

        TypeArgumentQualifier<?> that = (TypeArgumentQualifier<?>) o;
        return Arrays.equals(typeArguments, that.typeArguments);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(typeArguments);
    }

    @Override
    public String toString() {
        return "<" + Arrays.stream(typeArguments).map(Class::getSimpleName).collect(Collectors.joining(",")) + ">";
    }
}
