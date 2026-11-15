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
 * A Java interface with several methods of one name: two a class has to write, which take as many parameters, and
 * one the interface writes itself, which takes more.
 */
public interface Handled {

    String handle(String name);

    String handle(Integer number);

    @Get("/handled/{name}/{times}")
    default String handle(String name, int times) {
        return handle(name).repeat(times);
    }

    String echo(Object value);

    default String echo(String value) {
        return "written in Java for " + value;
    }

    default String all() {
        return handle("a") + ", " + handle(Integer.valueOf(2)) + ", " + handle("b", 2) + ", " + echo((Object) 5) + ", " + echo("text");
    }
}
