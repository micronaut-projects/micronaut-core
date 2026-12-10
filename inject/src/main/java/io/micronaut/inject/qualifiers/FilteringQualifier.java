/*
 * Copyright 2017-2023 original authors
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
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.QualifiedBeanType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.stream.Stream;

/**
 * A variation of {@link Qualifier} that is a simple filter.
 *
 * @param <T> The qualifier type
 * @author Denis Stepanov
 * @since 4.2.0
 */
@Internal
public abstract class FilteringQualifier<T> implements Qualifier<T> {

    /**
     * The type the beans this qualifier selects are indexed by, when the compile-time index is an exhaustive
     * answer for it. A qualifier that reports one can be answered by looking that type up in the index instead
     * of filtering every bean definition reference.
     *
     * <p>An {@link Argument} rather than a {@link Class} so that the qualifier holds the one the index is keyed
     * by, instead of a new one being built on every lookup.</p>
     *
     * @return The indexed type, or {@code null} when the qualifier has to be answered by filtering
     * @since 5.2.0
     */
    @Nullable
    public Argument<?> getIndexedArgument() {
        return null;
    }

    @Override
    public <BT extends BeanType<T>> Stream<BT> reduce(Class<T> beanType, Stream<BT> candidates) {
        return candidates.filter(candidate -> doesQualify(beanType, candidate));
    }

    @Override
    public boolean doesQualify(Class<T> beanType, Collection<? extends BeanType<T>> candidates) {
        for (BeanType<T> candidate : candidates) {
            if (doesQualify(beanType, candidate)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean doesQualifyQualified(Class<T> beanType, Collection<? extends QualifiedBeanType<T>> candidates) {
        for (QualifiedBeanType<T> candidate : candidates) {
            if (doesQualify(beanType, candidate)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public <BT extends BeanType<T>> Collection<BT> filter(Class<T> beanType, Collection<BT> candidates) {
        int size = candidates.size();
        if (size == 0) {
            return Collections.emptyList();
        }
        if (size == 1) {
            return doesQualify(beanType, candidates.iterator().next()) ? candidates : Collections.emptyList();
        }
        Collection<BT> result = new ArrayList<>(size);
        for (BT candidate : candidates) {
            if (doesQualify(beanType, candidate)) {
                result.add(candidate);
            }
        }
        return result;
    }

    @Override
    public <BT extends QualifiedBeanType<T>> Collection<BT> filterQualified(Class<T> beanType, Collection<BT> candidates) {
        int size = candidates.size();
        if (size == 0) {
            return Collections.emptyList();
        }
        if (size == 1) {
            return doesQualify(beanType, candidates.iterator().next()) ? candidates : Collections.emptyList();
        }
        Collection<BT> result = new ArrayList<>(size);
        for (BT candidate : candidates) {
            if (doesQualify(beanType, candidate)) {
                result.add(candidate);
            }
        }
        return result;
    }
}
