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
package io.micronaut.typescript.annotation.processing.test.fixture;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * An annotation of a class for which a visitor writes the Java source of another, a bean whose name does not start
 * with that of the class.
 */
@Retention(RetentionPolicy.RUNTIME)
public @interface Carded {

    /**
     * @return The name of one more class, which is written for every class that has this annotation with the name
     */
    String box() default "";

    /**
     * @return Whether the visitor says which class it writes the other for
     */
    boolean said() default true;
}
