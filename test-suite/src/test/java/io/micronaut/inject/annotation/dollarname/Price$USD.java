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
package io.micronaut.inject.annotation.dollarname;

/**
 * A top-level class whose own name holds the character the JVM puts between a nested class and the class enclosing
 * it. A generator that reads the name alone takes it for a nested class and writes its class literal as
 * {@code Price.USD.class}, which names no class and so does not compile as source.
 */
public class Price$USD {
}
