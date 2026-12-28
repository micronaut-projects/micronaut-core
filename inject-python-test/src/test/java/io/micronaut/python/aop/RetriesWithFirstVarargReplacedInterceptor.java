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
package io.micronaut.python.aop;

import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import org.jspecify.annotations.Nullable;

/**
 * Replaces the first element of the varargs array of {@code byte[]} with {@code "Z"}, then runs the
 * method and retries it with {@code proceed(this)}, joining both results.
 */
public class RetriesWithFirstVarargReplacedInterceptor implements MethodInterceptor<Object, Object> {

    @Override
    public @Nullable Object intercept(MethodInvocationContext<Object, Object> context) {
        byte[][] buffers = (byte[][]) context.getParameterValues()[0];
        buffers[0] = new byte[] {'Z'};
        Object first = context.proceed();
        Object second = context.proceed(this);
        return first + "/" + second;
    }
}
