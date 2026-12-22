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
import java.util.Iterator;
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
    public <B extends BeanType<T>> Stream<B> reduce(Class<T> beanType, Stream<B> candidates) {
        return filterCandidates(beanType, candidates.iterator()).stream();
    }

    @Override
    public <B extends BeanType<T>> Collection<B> filter(Class<T> beanType, Collection<B> candidates) {
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }
        return filterCandidates(beanType, candidates.iterator());
    }

    @Override
    public <B extends QualifiedBeanType<T>> Collection<B> filterQualified(Class<T> beanType, Collection<B> candidates) {
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }
        return filterCandidates(beanType, candidates.iterator());
    }

    private <B extends BeanType<T>> Collection<B> filterCandidates(Class<T> beanType, Iterator<B> candidates) {
        if (!candidates.hasNext()) {
            return Collections.emptyList();
        }
        int bestScore = Integer.MAX_VALUE;
        List<B> best = null;
        while (candidates.hasNext()) {
            B candidate = candidates.next();
            int score = scoreCandidate(beanType, candidate);
            if (score >= 0 && score <= bestScore) {
                if (best == null) {
                    best = new ArrayList<>(2);
                } else if (score < bestScore) {
                    best.clear();
                }
                bestScore = score;
                best.add(candidate);
            }
        }
        return best != null ? best : Collections.emptyList();
    }

    private int scoreCandidate(Class<T> beanType, BeanType<T> candidate) {
        if (!beanType.isAssignableFrom(candidate.getBeanType())) {
            return -1;
        }
        if (candidate instanceof BeanDefinition<?> definition) {
            List<Argument<?>> arguments = definition.getTypeArguments(beanType);
            int result = -1;
            if (arguments.size() == typeArguments.length) {
                result = 0;
                for (int i = 0; i < typeArguments.length && result >= 0; i++) {
                    result = addTypeScore(result, i, arguments.get(i).getType());
                }
            }
            if (LOG.isTraceEnabled() && result < 0) {
                LOG.trace("Bean type {} is not compatible with candidate generic types [{}] of candidate {}", beanType, CollectionUtils.toString(arguments), candidate);
            }
            return result;
        }
        Class<?>[] classes = GenericTypeUtils.resolveTypeArguments(candidate.getBeanType(), beanType);
        int result = -1;
        if (classes.length == typeArguments.length) {
            result = 0;
            for (int i = 0; i < typeArguments.length && result >= 0; i++) {
                result = addTypeScore(result, i, classes[i]);
            }
        }
        if (LOG.isTraceEnabled() && result < 0) {
            LOG.trace("Bean type {} is not compatible with candidate generic types [{}] of candidate {}", beanType, Arrays.toString(classes), candidate);
        }
        return result;
    }

    /**
     * Adds the distance of the candidate type argument to the requested type argument at the given index.
     *
     * @param current The current score
     * @param index The type argument index
     * @param candidateType The candidate type argument
     * @return The new score or -1 if the candidate type argument is not compatible
     */
    private int addTypeScore(int current, int index, Class<?> candidateType) {
        Class<?> target = typeArguments[index];
        if (target == Object.class || candidateType == target) {
            return current;
        }
        int distance = hierarchies[index].indexOf(candidateType);
        return distance == -1 ? -1 : current + distance;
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
