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
package io.micronaut.typescript.annotation.processing.test.fixture.annotations;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Takes arrays of every kind.
 */
@Retention(RetentionPolicy.RUNTIME)
public @interface Arrays {
    boolean[] booleans() default {};

    byte[] bytes() default {};

    char[] chars() default {};

    double[] doubles() default {};

    float[] floats() default {};

    int[] ints() default {};

    long[] longs() default {};

    short[] shorts() default {};

    String[] strings() default {};

    Class<?>[] classes() default {};

    Fruit[] fruits() default {};

    Nested[] annotations() default {};
}
