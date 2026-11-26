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

import java.util.List;

/**
 * A generic Java interface whose method takes its type variable inside another type, as an authentication provider
 * takes the request it is asked for: a class that implements it without naming a type argument has to override the
 * method all the same.
 *
 * @param <T> What is judged
 */
public interface Judge<T> {

    /**
     * @param subject What is judged
     * @param others What it is judged among
     * @return The judgement
     */
    String judge(T subject, List<T> others);
}
