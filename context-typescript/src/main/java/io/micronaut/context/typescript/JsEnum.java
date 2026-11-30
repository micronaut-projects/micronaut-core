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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.UsedByGeneratedCode;

/**
 * What the Java enum the build writes for an {@code enum} of TypeScript implements. A member of an {@code enum} is a
 * string or a number in JavaScript, and a constant in Java: the constant keeps that value, and is handed to
 * JavaScript as it.
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsEnum {

    /**
     * @return What the member is in JavaScript: a string or a number
     */
    Object jsValue();
}
