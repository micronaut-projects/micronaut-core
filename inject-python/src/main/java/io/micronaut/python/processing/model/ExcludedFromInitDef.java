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
 * The value the processor's parser records, as {@link AttributeDef#value()}, for a dataclass field declared
 * {@code field(init=False, ...)}: the generated {@code __init__} does not take the field and Python code initializes
 * it. Like {@link UnevaluatedDefaultDef}, it is not a value the generated code can reproduce (the processor does not
 * run user code), so it stands in for the {@code field(...)} call, which has no literal value either way. Whether the
 * field has a default is still given by {@link AttributeDef#hasDefaultValue()}.
 *
 * @param expression The source of the {@code field(...)} call
 * @since 5.2.27
 */
@Internal
public record ExcludedFromInitDef(String expression) {

    public ExcludedFromInitDef {
        Objects.requireNonNull(expression, "Field expression cannot be null");
    }

    @Override
    public String toString() {
        return expression;
    }
}
