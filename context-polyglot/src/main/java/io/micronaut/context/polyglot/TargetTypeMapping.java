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
package io.micronaut.context.polyglot;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import org.graalvm.polyglot.Value;

/**
 * Tells the host access of a guest language how a value of the language becomes one Java type, so that a guest object
 * handed to a Java method arrives as the Java type that stands for it. The run-time support of a language registers
 * the mappings it finds with the contexts it creates, and decides which values a mapping applies to.
 *
 * @param <T> The Java type
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface TargetTypeMapping<T> {

    /**
     * The Java class this mapping produces.
     *
     * @return The exact target class
     */
    Class<T> targetType();

    /**
     * Further Java classes this mapping can satisfy, such as the interfaces the target class implements.
     *
     * @return The erased classes, none by default
     */
    default Class<?>[] assignableTargetTypes() {
        return new Class<?>[0];
    }

    /**
     * Converts a value of the guest language to the target type.
     *
     * @param value The value
     * @return The Java object that stands for it
     */
    T convert(Value value);
}
