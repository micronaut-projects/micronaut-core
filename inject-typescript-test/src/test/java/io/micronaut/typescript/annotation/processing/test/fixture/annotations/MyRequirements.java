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

import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Holds the annotation that may be written more than once.
 */
@Retention(RetentionPolicy.RUNTIME)
public @interface MyRequirements {
    MyRequires[] value();

    /**
     * May be written more than once, and is declared by another type.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(MyRequirements.Inners.class)
    @interface Inner {
        String property() default "";
    }

    /**
     * Holds the annotation that is declared here.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @interface Inners {
        Inner[] value();
    }
}
