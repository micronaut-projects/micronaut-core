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
 * Says that a parameter of a method written in TypeScript is checked by a schema of TypeScript: the source writes
 * {@code @Checked(Draft)}, with the function of that name of the module {@code micronaut}, and {@code Draft} is a
 * Standard Schema, as a schema of Zod, Valibot or ArkType is. This annotation is what the parameter has to Java.
 *
 * <p>Java declares such a parameter as an {@code Object} and hands over the value as it arrived: the map and the
 * lists a body of JSON was read as, the text of a query value, or nothing. The schema is given that value as plain
 * data, and what it answers is what the method is given. A value the schema refuses throws a
 * {@link SchemaValidationException}, which an HTTP server answers with the status 400.</p>
 *
 * @since 5.4.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
@Experimental
public @interface Checked {

    /**
     * @return The Java type of what the schema takes, where the build wrote one: the type of the data a caller
     *     sends, which is not that of what the method is given where the schema has defaults or changes a value.
     *     {@code Object} where the build knows none.
     */
    Class<?> input() default Object.class;
}
