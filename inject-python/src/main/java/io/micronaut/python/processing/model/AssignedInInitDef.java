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
package io.micronaut.python.processing.model;

import io.micronaut.core.annotation.Internal;

import java.util.Objects;

/**
 * The value the processor's parser records, as {@link AttributeDef#value()}, for an attribute that a handwritten
 * {@code __init__} assigns from one of its parameters ({@code self.alias = raw}) and the class body does not declare.
 * The attribute is a readable property, but not a field Python's {@code dataclasses} knows of: a dataclass subclass
 * does not take it as an argument of its generated {@code __init__}. It has no literal value.
 *
 * @param parameter The name of the {@code __init__} parameter the attribute is assigned from
 * @since 5.2.27
 */
@Internal
public record AssignedInInitDef(String parameter) {

    public AssignedInInitDef {
        Objects.requireNonNull(parameter, "Parameter name cannot be null");
    }

    @Override
    public String toString() {
        return parameter;
    }
}
