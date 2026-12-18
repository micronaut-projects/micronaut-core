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
 * Has members with defaults of every kind, and some without one.
 */
@Retention(RetentionPolicy.RUNTIME)
public @interface Defaults {
    int num() default 10;

    String value() default "";

    boolean bool() default false;

    Named ann() default @Named("foo");

    int[] intArray1() default {};

    int[] intArray2() default {1, 2, 3};

    int[] intArray3();

    String[] stringArray1() default {};

    String[] stringArray2() default {""};

    String[] stringArray3() default {"A"};

    String[] stringArray4();

    boolean[] boolArray1() default {};

    boolean[] boolArray2() default {true};

    boolean[] boolArray3() default {false};

    boolean[] boolArray4();

    Fruit[] fruitArray1() default {};

    Fruit[] fruitArray2() default {Fruit.PLUM};

    Fruit[] fruitArray3() default {Fruit.APPLE, Fruit.PEAR};

    Fruit[] fruitArray4();

    Class<?>[] classesArray1() default {};

    Class<?>[] classesArray2() default {String.class};

    Named[] annotationsArray1() default {};

    Named[] annotationsArray2() default {@Named("foo"), @Named("bar")};

    /**
     * The value of a member.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @interface Named {
        String value() default "";
    }
}
