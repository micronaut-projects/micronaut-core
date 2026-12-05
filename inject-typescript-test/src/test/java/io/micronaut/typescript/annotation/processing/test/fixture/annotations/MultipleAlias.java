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
import io.micronaut.context.annotation.ConfigurationReader;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Has members that are each another name for the other, and for a member of another annotation.
 */
@Retention(RetentionPolicy.RUNTIME)
public @interface MultipleAlias {
    @AliasFor(annotation = ConfigurationReader.class, member = "value")
    @AliasFor(member = "id")
    String value() default "";

    @AliasFor(annotation = ConfigurationReader.class, member = "value")
    @AliasFor(member = "value")
    String id() default "";
}
