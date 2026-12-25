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

import io.micronaut.http.annotation.Get;

/**
 * Routes declared by a Java interface, for a controller written in TypeScript to implement: one it has to write and
 * one the interface implements.
 */
public interface GreetingApi {

    @Get("/api/greet/{name}")
    String greet(String name);

    @Get("/api/shout/{name}")
    default String shout(String name) {
        return greet(name).toUpperCase();
    }
}
