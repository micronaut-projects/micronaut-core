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
package io.micronaut.inject.qualifiers;

import io.micronaut.context.Qualifier;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.QualifiedBeanType;

import java.util.Collection;
import java.util.stream.Stream;

/**
 * The qualifier of an {@link io.micronaut.context.annotation.EachBean @EachBean} bean whose origin bean is
 * {@link io.micronaut.context.annotation.Primary @Primary} and has no other qualifier, when it is not the only primary
 * bean of its type.
 *
 * <p>It selects the primary beans, as {@link PrimaryQualifier} does. Only when there are several of them does it
 * select the origin bean, or the beans that are derived from it. A primary bean that is not derived from the origin is
 * therefore still selected when it is the only one.</p>
 *
 * @param <T> The type
 * @since 5.3.4
 */
@Internal
public final class EachBeanPrimaryQualifier<T> implements Qualifier<T> {

    private final PrimaryQualifier<T> primaryQualifier = PrimaryQualifier.instance();
    private final EachBeanQualifier<T> origin;

    /**
     * @param beanDefinition The definition of the origin bean
     */
    public EachBeanPrimaryQualifier(BeanDefinition<?> beanDefinition) {
        this.origin = new EachBeanQualifier<>(beanDefinition);
    }

    @Override
    public <BT extends BeanType<T>> Stream<BT> reduce(Class<T> beanType, Stream<BT> candidates) {
        return filter(beanType, candidates.toList()).stream();
    }

    @Override
    public boolean doesQualify(Class<T> beanType, BeanType<T> candidate) {
        return primaryQualifier.doesQualify(beanType, candidate);
    }

    @Override
    public boolean doesQualify(Class<T> beanType, QualifiedBeanType<T> candidate) {
        return primaryQualifier.doesQualify(beanType, candidate);
    }

    @Override
    public <BT extends BeanType<T>> Collection<BT> filter(Class<T> beanType, Collection<BT> candidates) {
        return preferOrigin(beanType, primaryQualifier.filter(beanType, candidates));
    }

    @Override
    public <BT extends QualifiedBeanType<T>> Collection<BT> filterQualified(Class<T> beanType, Collection<BT> candidates) {
        return preferOrigin(beanType, primaryQualifier.filterQualified(beanType, candidates));
    }

    private <BT extends BeanType<T>> Collection<BT> preferOrigin(Class<T> beanType, Collection<BT> primaries) {
        if (primaries.size() < 2) {
            return primaries;
        }
        Collection<BT> ofOrigin = origin.filter(beanType, primaries);
        return ofOrigin.isEmpty() ? primaries : ofOrigin;
    }

    @Override
    public boolean contains(Qualifier<T> qualifier) {
        return equals(qualifier) || primaryQualifier.contains(qualifier) || origin.contains(qualifier);
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof EachBeanPrimaryQualifier<?> that && origin.equals(that.origin);
    }

    @Override
    public int hashCode() {
        return origin.hashCode();
    }

    @Override
    public String toString() {
        return primaryQualifier.toString();
    }
}
