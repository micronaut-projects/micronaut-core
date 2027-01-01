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

import io.micronaut.core.annotation.InstantiatedMember;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Has a member that is an object of the class it names.
 */
@Retention(RetentionPolicy.RUNTIME)
public @interface Instantiated {
    @InstantiatedMember
    Class<?> value();

    /**
     * What the member makes an object of.
     */
    class ToInstantiate {
    }
}
