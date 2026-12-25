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
 * Implemented by the Java type generated for a TypeScript class. Where such an object is handed to JavaScript, as an
 * argument or to the constructor of another class, JavaScript receives the object of the same event loop that stands
 * behind it, so that two TypeScript classes call each other directly.
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsBeanHolder {

    /**
     * @return The JavaScript objects behind this Java object
     */
    JsBean micronautJsBean();
}
