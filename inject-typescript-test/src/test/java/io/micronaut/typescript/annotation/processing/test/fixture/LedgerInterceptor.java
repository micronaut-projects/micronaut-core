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

import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import jakarta.inject.Singleton;

/**
 * Implements the methods of a {@link Ledger}, and says which thread each ran on.
 */
@Singleton
public class LedgerInterceptor implements MethodInterceptor<Object, Object> {

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        return switch (context.getMethodName()) {
            case "keep" -> context.getParameterValues()[0];
            case "refuse" -> throw new IllegalStateException(String.valueOf(context.getParameterValues()[0]));
            default -> Thread.currentThread().isVirtual() ? "virtual" : Thread.currentThread().getName();
        };
    }
}
