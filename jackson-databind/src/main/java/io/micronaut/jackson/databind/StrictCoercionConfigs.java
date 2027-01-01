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
package io.micronaut.jackson.databind;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionConfigs;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

import java.net.URI;
import java.util.Locale;

/**
 * Reject the coercions of strict reads before the rules of the original mapper, which Jackson
 * would otherwise consult first when they target a class.
 */
@Internal
final class StrictCoercionConfigs extends CoercionConfigs {

    private final CoercionConfigs delegate;

    StrictCoercionConfigs(CoercionConfigs delegate) {
        this.delegate = delegate;
    }

    /**
     * Whether strict coercion is active in the config. A mapper derived with rebuild() has the
     * coercion rules of the original mapper again, so it is not strict in this sense.
     *
     * @param config The config of a mapper
     * @return Whether these coercion configs answer first
     */
    static boolean isActive(DeserializationConfig config) {
        // the config does not expose its coercion configs, and Jackson's own never return null
        return config.findCoercionAction(LogicalType.Untyped, Probe.class, CoercionInputShape.String) == null;
    }

    @Override
    public @Nullable CoercionAction findCoercion(DeserializationConfig config, LogicalType targetType,
                                                 Class<?> targetClass, CoercionInputShape inputShape) {
        if (targetClass == Probe.class) {
            return null;
        }
        return rejects(targetType, targetClass, inputShape)
            ? CoercionAction.Fail
            : delegate.findCoercion(config, targetType, targetClass, inputShape);
    }

    @Override
    public CoercionAction findCoercionFromBlankString(DeserializationConfig config, LogicalType targetType,
                                                      Class<?> targetClass, CoercionAction actionIfBlankNotAllowed) {
        // a blank string is an empty string to strict reads
        return rejects(targetType, targetClass, CoercionInputShape.EmptyString)
            ? CoercionAction.Fail
            : delegate.findCoercionFromBlankString(config, targetType, targetClass, actionIfBlankNotAllowed);
    }

    @Override
    public CoercionConfigs snapshot() {
        return new StrictCoercionConfigs(delegate.snapshot());
    }

    /**
     * Whether strict reads reject the input.
     *
     * @param type The logical type Jackson looks the coercion up with
     * @param target The target class
     * @param input The input shape
     * @return Whether the coercion fails
     */
    static boolean rejects(@Nullable LogicalType type, @Nullable Class<?> target, CoercionInputShape input) {
        if (target == char.class || target == Character.class) {
            // Jackson looks characters up as integers, but they are text to strict reads
            return rejects(LogicalType.Textual, input);
        }
        if (type == LogicalType.OtherScalar && input == CoercionInputShape.EmptyString) {
            // types read from text read an empty string as null, except these empty values
            return target != URI.class && target != Locale.class;
        }
        return type != null && rejects(type, input);
    }

    /**
     * Whether strict reads reject the input for every class of the logical type.
     *
     * @param type The logical type
     * @param input The input shape
     * @return Whether the coercion fails
     */
    static boolean rejects(LogicalType type, CoercionInputShape input) {
        // a switch, because Jackson asks for every coercion check, including each integer read
        // into a floating-point type
        return switch (type) {
            case Enum -> input == CoercionInputShape.Integer || isEmpty(input);
            case POJO, Map, DateTime -> isEmpty(input);
            case Collection, Array -> input == CoercionInputShape.EmptyString;
            case Textual -> input == CoercionInputShape.Integer || input == CoercionInputShape.Float
                || input == CoercionInputShape.Boolean || input == CoercionInputShape.EmptyArray;
            case Boolean -> input == CoercionInputShape.Integer || input == CoercionInputShape.Float
                || input == CoercionInputShape.String || isEmpty(input);
            case Integer -> input == CoercionInputShape.Float || input == CoercionInputShape.Boolean
                || input == CoercionInputShape.String || isEmpty(input);
            case Float -> input == CoercionInputShape.Boolean || input == CoercionInputShape.String || isEmpty(input);
            case OtherScalar -> input == CoercionInputShape.EmptyArray;
            default -> false;
        };
    }

    private static boolean isEmpty(CoercionInputShape input) {
        return input == CoercionInputShape.EmptyString || input == CoercionInputShape.EmptyArray;
    }

    /**
     * The target class that {@link #isActive(DeserializationConfig)} asks for, which no mapper reads.
     */
    private static final class Probe {
    }
}
