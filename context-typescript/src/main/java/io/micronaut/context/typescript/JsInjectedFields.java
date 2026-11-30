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
import org.jspecify.annotations.Nullable;

/**
 * Implemented by the Java type generated for a TypeScript class that has fields Micronaut injects. Micronaut sets
 * the fields of the Java object, as it sets those of a Java class. The JavaScript object of an event loop is assigned
 * what they hold when the loop creates it, which is after the constructor of the class has run.
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsInjectedFields {

    /**
     * @return The name of each injected field as TypeScript declares it, followed by what the field holds. A
     *     {@link JsBlockingMethods} is given as a view of its object whose blocking methods return promises.
     */
    @Nullable Object[] micronautJsFields();
}
