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

import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanResolutionContext;
import io.micronaut.context.Qualifier;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.inject.BeanType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QualifierAndEventOptimizationTest {

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void typeArgumentQualifierMatchesAndFiltersWithoutStreams() {
        Qualifier<Handler> subQualifier = Qualifiers.byTypeArguments(SubPayload.class);
        Qualifier<Handler> objQualifier = Qualifiers.byTypeArguments(Object.class);

        BeanType<Handler> baseBean = simpleBeanType(BaseHandler.class);
        BeanType<Handler> midBean = simpleBeanType(MidHandler.class);
        BeanType<Handler> subBean = simpleBeanType(SubHandler.class);
        BeanType<Handler> strBean = simpleBeanType(StringHandler.class);
        BeanType<Handler> rawBean = simpleBeanType(RawHandler.class);

        assertTrue(subQualifier.filter(Handler.class, Collections.emptyList()).isEmpty());
        assertEquals(List.of(baseBean), subQualifier.filter(Handler.class, List.of(baseBean)));
        assertTrue(subQualifier.filter(Handler.class, List.of(strBean)).isEmpty());

        Collection<BeanType<Handler>> matched = subQualifier.filter(Handler.class, List.of(baseBean, midBean, subBean, strBean, rawBean));
        assertEquals(List.of(baseBean, midBean, subBean, rawBean), matched);

        Collection<BeanType<Handler>> allMatched = objQualifier.filter(Handler.class, List.of(baseBean, strBean, rawBean));
        assertEquals(List.of(baseBean, strBean, rawBean), allMatched);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void closestTypeArgumentQualifierPicksClosestAndPreservesTies() {
        Qualifier<Handler> closestSub = Qualifiers.byTypeArgumentsClosest(SubPayload.class);
        Qualifier<Handler> closestMid = Qualifiers.byTypeArgumentsClosest(MidPayload.class);

        BeanType<Handler> baseBean = simpleBeanType(BaseHandler.class);
        BeanType<Handler> midBean = simpleBeanType(MidHandler.class);
        BeanType<Handler> subBean = simpleBeanType(SubHandler.class);
        BeanType<Handler> subBean2 = simpleBeanType(SubHandler2.class);
        BeanType<Handler> strBean = simpleBeanType(StringHandler.class);

        assertTrue(closestSub.filter(Handler.class, Collections.emptyList()).isEmpty());
        assertTrue(closestSub.filter(Handler.class, List.of(strBean)).isEmpty());

        assertEquals(List.of(subBean), closestSub.filter(Handler.class, List.of(baseBean, midBean, subBean, strBean)));
        assertEquals(List.of(subBean, subBean2), closestSub.filter(Handler.class, List.of(baseBean, subBean, midBean, subBean2)));
        assertEquals(List.of(midBean), closestMid.filter(Handler.class, List.of(baseBean, midBean, subBean, strBean)));
        assertEquals(List.of(midBean), closestMid.reduce(Handler.class, List.of(baseBean, midBean, subBean, strBean).stream()).toList());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void compositeQualifierShortCircuitsEmptyCandidates() {
        Qualifier<Handler> nonFiltering = new Qualifier<>() {
            @Override
            public <BT extends BeanType<Handler>> java.util.stream.Stream<BT> reduce(Class<Handler> beanType, java.util.stream.Stream<BT> candidates) {
                return candidates;
            }
        };
        int[] secondCalled = {0};
        Qualifier<Handler> counting = new Qualifier<>() {
            @Override
            public <BT extends BeanType<Handler>> java.util.stream.Stream<BT> reduce(Class<Handler> beanType, java.util.stream.Stream<BT> candidates) {
                secondCalled[0]++;
                return candidates;
            }
        };
        Qualifier<Handler> composite = Qualifiers.byQualifiers(Qualifiers.byTypeArguments(String.class), nonFiltering, counting);
        BeanType<Handler> baseBean = simpleBeanType(BaseHandler.class);

        Collection<BeanType<Handler>> filtered = composite.filter(Handler.class, List.of(baseBean));
        assertTrue(filtered.isEmpty());
        assertEquals(0, secondCalled[0]);
    }

    @Test
    void applicationEventPublisherFactoryIsolatesIndexesArrayAndReusesExposedTypes() {
        io.micronaut.context.event.ApplicationEventPublisherFactory<Object> factory =
            new io.micronaut.context.event.ApplicationEventPublisherFactory<>();
        Class<?>[] indexes = factory.getIndexes();
        assertEquals(1, indexes.length);
        assertEquals(io.micronaut.context.event.ApplicationEventPublisher.class, indexes[0]);
        indexes[0] = String.class;

        Class<?>[] nextIndexes = factory.getIndexes();
        assertEquals(1, nextIndexes.length);
        assertEquals(io.micronaut.context.event.ApplicationEventPublisher.class, nextIndexes[0]);

        assertSame(factory.getExposedTypes(), factory.getExposedTypes());
        assertFalse(factory.getExposedTypes().isEmpty());
    }

    @SuppressWarnings("unchecked")
    private static <T> BeanType<T> simpleBeanType(Class<?> implType) {
        return new BeanType<>() {
            @Override
            public Class<T> getBeanType() {
                return (Class<T>) implType;
            }

            @Override
            public AnnotationMetadata getAnnotationMetadata() {
                return AnnotationMetadata.EMPTY_METADATA;
            }

            @Override
            public boolean isEnabled(BeanContext context, @Nullable BeanResolutionContext resolutionContext) {
                return true;
            }
        };
    }

    interface Handler<T> {
    }

    static class BasePayload {
    }

    static class MidPayload extends BasePayload {
    }

    static class SubPayload extends MidPayload {
    }

    static class BaseHandler implements Handler<BasePayload> {
    }

    static class MidHandler implements Handler<MidPayload> {
    }

    static class SubHandler implements Handler<SubPayload> {
    }

    static class SubHandler2 implements Handler<SubPayload> {
    }

    static class StringHandler implements Handler<String> {
    }

    @SuppressWarnings("rawtypes")
    static class RawHandler implements Handler {
    }
}
