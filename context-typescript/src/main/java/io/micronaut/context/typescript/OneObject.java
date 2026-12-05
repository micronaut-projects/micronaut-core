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
 * Says that a bean written in TypeScript has one object, on one event loop, as a Java bean has. A bean otherwise has
 * an object on every loop, so what one call leaves in a field a call on another loop does not find. This is for the
 * bean whose fields hold what later calls read: a counter, a list of what it saw, a session.
 *
 * <p>A call from another loop is carried to the loop of the object and the calling loop waits for it, and a class on
 * another loop that is given the bean is given its Java object, whose methods do that. A bean whose class extends a
 * Java class has one object already.</p>
 *
 * @since 5.4.0
 */
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
@Experimental
public @interface OneObject {
}
