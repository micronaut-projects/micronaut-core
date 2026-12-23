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
package io.micronaut.core.convert;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.StringUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The converter that converts {@link CharSequence} to an enum.
 *
 * @param <T> T The enum type
 * @author Denis Stepanov
 * @since 4.2.0
 */
@Internal
public final class CharSequenceToEnumConverter<T extends Enum<T>> implements TypeConverter<CharSequence, T> {

    private static final ClassValue<EnumLookup> ENUM_LOOKUPS = new ClassValue<>() {
        @Override
        protected EnumLookup computeValue(Class<?> type) {
            Enum<?>[] constants = (Enum<?>[]) type.getEnumConstants();
            if (constants == null || constants.length == 0) {
                return new EnumLookup(new Enum<?>[0], Map.of());
            }
            Map<String, Enum<?>> byName = HashMap.newHashMap(constants.length);
            for (Enum<?> constant : constants) {
                byName.put(constant.name(), constant);
            }
            return new EnumLookup(constants, byName);
        }
    };

    @Override
    @SuppressWarnings("unchecked")
    public Optional<T> convert(CharSequence charSequence, Class<T> targetType, ConversionContext context) {
        if (StringUtils.isEmpty(charSequence)) {
            return Optional.empty();
        }
        String stringValue = charSequence.toString();
        EnumLookup lookup = ENUM_LOOKUPS.get(targetType);
        Enum<?> val = lookup.byName.get(stringValue);
        if (val != null) {
            return Optional.of((T) val);
        }
        String envName = NameUtils.environmentName(stringValue);
        if (!envName.equals(stringValue)) {
            val = lookup.byName.get(envName);
            if (val != null) {
                return Optional.of((T) val);
            }
        }
        for (Enum<?> constant : lookup.constants) {
            if (constant.toString().equals(stringValue)) {
                return Optional.of((T) constant);
            }
        }
        context.reject(charSequence, new IllegalArgumentException(
            "No enum constant " + targetType.getName() + "." + stringValue
        ));
        return Optional.empty();
    }

    /**
     * The constants of an enum type and their names: compared by identity, as the lookup is cached per type.
     *
     * @param constants The constants
     * @param byName    The constants by name
     */
    @SuppressWarnings("java:S6218") // never compared or printed: it is only the cached value of a type
    private record EnumLookup(Enum<?>[] constants, Map<String, Enum<?>> byName) {
    }
}
