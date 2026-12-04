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
import io.micronaut.inject.QualifiedBeanType;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/**
 * A {@link io.micronaut.context.Qualifier} that qualifies beans by generic type arguments and only
 * returns the candidates that most closely match.
 *
 * @param <T> The type
 * @author James Kleeh
 * @since 1.1.1
 */
@Internal
public final class ClosestTypeArgumentQualifier<T> implements Qualifier<T> {

    private static final Logger LOG = ClassUtils.getLogger(ClosestTypeArgumentQualifier.class);
    private final List<Class<?>>[] hierarchies;
    private final Class<?>[] typeArguments;

    /**
     * @param typeArguments The type arguments
     */
    ClosestTypeArgumentQualifier(Class<?>... typeArguments) {
        this.typeArguments = typeArguments;
        this.hierarchies = new List[typeArguments.length];
        for (int i = 0 ; i < typeArguments.length; i++) {
            hierarchies[i] = ClassUtils.resolveHierarchy(typeArguments[i]);
        }
    }

    /**
     * @return The type arguments
     */
    public Class<?>[] getTypeArguments() {
        return typeArguments;
    }

    @Override
    public <BT extends BeanType<T>> Stream<BT> reduce(Class<T> beanType, Stream<BT> candidates) {
        return filterCandidates(beanType, candidates.toList()).stream();
    }

    @Override
    public <BT extends BeanType<T>> Collection<BT> filter(Class<T> beanType, Collection<BT> candidates) {
        return filterCandidates(beanType, candidates);
    }

    @Override
    public <BT extends QualifiedBeanType<T>> Collection<BT> filterQualified(Class<T> beanType, Collection<BT> candidates) {
        return filterCandidates(beanType, candidates);
    }

    private <BT extends BeanType<T>> Collection<BT> filterCandidates(Class<T> beanType, Collection<BT> candidates) {
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }
        int bestScore = Integer.MAX_VALUE;
        List<BT> best = null;
        for (BT candidate : candidates) {
            if (!beanType.isAssignableFrom(candidate.getBeanType())) {
                continue;
            }
            int score = compareCandidate(beanType, candidate);
            if (score < 0) {
                continue;
            }
            if (score < bestScore) {
                bestScore = score;
                if (best == null) {
                    best = new ArrayList<>(2);
                } else {
                    best.clear();
                }
                best.add(candidate);
            } else if (score == bestScore && best != null) {
                best.add(candidate);
            }
        }
        return best != null ? best : Collections.emptyList();
    }

    private <BT extends BeanType<T>> int compareCandidate(Class<T> beanType, BT candidate) {
        if (candidate instanceof BeanDefinition<?> definition) {
            List<Argument<?>> arguments = definition.getTypeArguments(beanType);
            int result = compareArguments(arguments);
            if (LOG.isTraceEnabled() && result < 0) {
                LOG.trace("Bean type {} is not compatible with candidate generic types [{}] of candidate {}", beanType, CollectionUtils.toString(arguments), candidate);
            }
            return result;
        }
        Class<?>[] classes = GenericTypeUtils.resolveTypeArguments(candidate.getBeanType(), beanType);
        int result = compareClasses(classes);
        if (LOG.isTraceEnabled() && result < 0) {
            LOG.trace("Bean type {} is not compatible with candidate generic types [{}] of candidate {}", beanType, Arrays.toString(classes), candidate);
        }
        return result;
    }

    private int compareArguments(List<Argument<?>> arguments) {
        int size = arguments.size();
        if (size == 0 && typeArguments.length == 0) {
            return 0;
        }
        if (size != typeArguments.length) {
            return -1;
        }
        int comparison = 0;
        for (int i = 0; i < size; i++) {
            Class<?> target = typeArguments[i];
            if (target == Object.class) {
                continue;
            }
            Class<?> left = arguments.get(i).getType();
            if (left == target) {
                continue;
            }
            int index = hierarchies[i].indexOf(left);
            if (index == -1) {
                return -1;
            }
            comparison += index;
        }
        return comparison;
    }

    private int compareClasses(Class<?>[] classes) {
        int size = classes.length;
        if (size == 0 && typeArguments.length == 0) {
            return 0;
        }
        if (size != typeArguments.length) {
            return -1;
        }
        int comparison = 0;
        for (int i = 0; i < size; i++) {
            Class<?> target = typeArguments[i];
            if (target == Object.class) {
                continue;
            }
            Class<?> left = classes[i];
            if (left == target) {
                continue;
            }
            int index = hierarchies[i].indexOf(left);
            if (index == -1) {
                return -1;
            }
            comparison += index;
        }
        return comparison;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ClosestTypeArgumentQualifier<?> that && Arrays.equals(typeArguments, that.typeArguments);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(typeArguments);
    }
}
