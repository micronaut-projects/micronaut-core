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

import io.micronaut.aop.Introduction;
import io.micronaut.context.annotation.Type;
import jakarta.inject.Singleton;

import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Marks a class whose abstract methods {@link ElsewhereInterceptor} implements on another thread.
 */
@Introduction
@Type(ElsewhereInterceptor.class)
@Singleton
@Documented
@Retention(RetentionPolicy.RUNTIME)
public @interface Elsewhere {
}
