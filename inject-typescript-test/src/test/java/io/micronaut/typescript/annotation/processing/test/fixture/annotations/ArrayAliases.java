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

import io.micronaut.context.annotation.AliasFor;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Has members that are another name for an array or an annotation.
 */
@Retention(RetentionPolicy.RUNTIME)
public @interface ArrayAliases {
    int[] intArray1() default {};

    int[] intArray2() default {};

    @AliasFor(member = "intArray1")
    int[] intArray1Alias();

    @AliasFor(member = "intArray2")
    int[] intArray2Alias();

    String[] stringArray1() default {};

    String[] stringArray2() default {};

    String[] stringArray3() default {};

    @AliasFor(member = "stringArray1")
    String[] stringArray1Alias();

    @AliasFor(member = "stringArray2")
    String[] stringArray2Alias();

    @AliasFor(member = "stringArray3")
    String[] stringArray3Alias();

    Fruit[] fruitArray1() default {};

    Fruit[] fruitArray2() default {};

    Fruit[] fruitArray3() default {};

    @AliasFor(member = "fruitArray1")
    Fruit[] fruitArray1Alias();

    @AliasFor(member = "fruitArray2")
    Fruit[] fruitArray2Alias();

    @AliasFor(member = "fruitArray3")
    Fruit[] fruitArray3Alias();

    Class<?>[] classesArray1() default {};

    Class<?>[] classesArray2() default {};

    @AliasFor(member = "classesArray1")
    Class<?>[] classesArray1Alias();

    @AliasFor(member = "classesArray2")
    Class<?>[] classesArray2Alias();

    Defaults.Named ann() default @Defaults.Named("default");

    @AliasFor(member = "ann")
    Defaults.Named annAlias();

    Defaults.Named[] annotationsArray1() default {};

    Defaults.Named[] annotationsArray2() default {};

    @AliasFor(member = "annotationsArray1")
    Defaults.Named[] annotationsArray1Alias();

    @AliasFor(member = "annotationsArray2")
    Defaults.Named[] annotationsArray2Alias();
}
