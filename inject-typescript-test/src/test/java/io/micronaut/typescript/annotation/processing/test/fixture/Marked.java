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

import java.lang.annotation.Annotation;

/**
 * A Java interface whose method returns the class of an annotation, as a binder of the HTTP client names the
 * annotation it binds.
 *
 * @param <A> The annotation
 */
public interface Marked<A extends Annotation> {

    /**
     * @return The type of the annotation
     */
    Class<A> getAnnotationType();
}
