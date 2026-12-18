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
package io.micronaut.context.python;

import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class GraalPyHostAccessFactoryMergeTest {

    @Test
    void mergeTargetTypeMappingsKeepsMultipleBeanInstancesOfSameImplementationClass() {
        TargetTypeMapping<String> first = new DynamicMapping<>(String.class);
        TargetTypeMapping<Integer> second = new DynamicMapping<>(Integer.class);

        Collection<TargetTypeMapping<?>> merged = GraalPyHostAccessFactory.mergeTargetTypeMappings(
            List.of(first, second),
            getClass().getClassLoader()
        );

        Set<Class<?>> targetTypes = merged.stream()
            .filter(DynamicMapping.class::isInstance)
            .map(TargetTypeMapping::targetType)
            .collect(Collectors.toSet());
        assertEquals(Set.of(String.class, Integer.class), targetTypes);
    }

    private record DynamicMapping<T>(Class<T> targetType) implements TargetTypeMapping<T> {
        @Override
        public T convert(Value value) {
            return null;
        }
    }
}
