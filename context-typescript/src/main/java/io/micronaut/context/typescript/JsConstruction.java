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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;

/**
 * What the Java type generated for a TypeScript class passes to the type it extends, to say that a subclass is being
 * created. Every generated type has a constructor that takes it and does nothing, beside the constructor the class
 * declares: a parameter of this type is one no TypeScript constructor has, so the two are never mistaken.
 */
@Internal
@UsedByGeneratedCode
public enum JsConstruction {

    /**
     * A subclass is being created, and creates what the object needs itself.
     */
    BY_SUBCLASS
}
