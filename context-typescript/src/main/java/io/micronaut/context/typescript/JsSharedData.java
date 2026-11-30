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
 * Implemented by the Java type generated for a TypeScript class the configuration is bound to. Such a class is data,
 * so JavaScript has a copy of an object of it, and it is a bean, of which there is one object: Micronaut binds that
 * object again in place when the configuration changes.
 *
 * <p>An event loop therefore makes one copy of the object, which every class on the loop is given, and the copy is
 * brought up to date when Micronaut has injected the object again. A class that holds it sees the configuration as
 * it is, however it came to hold it.</p>
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsSharedData extends JsDataObject {
}
