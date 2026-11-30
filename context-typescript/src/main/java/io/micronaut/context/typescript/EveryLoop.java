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

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Says that a method of a TypeScript class runs on every event loop when Java calls it, on the object each loop has
 * of the bean. A call that does not start from a request, such as an event or a schedule, otherwise runs once, on one
 * loop: this is for the method that has to reach the state of them all, to drop what each loop cached for example.
 *
 * <p>The method returns nothing, or a promise of nothing. A caller that is no event loop waits until every loop has
 * run it. An event loop runs its own call at once and does not wait for the others. A call made from TypeScript is an
 * ordinary call on the loop it is made on.</p>
 *
 * @since 5.4.0
 */
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.METHOD)
@Experimental
public @interface EveryLoop {
}
