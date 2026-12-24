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
package io.micronaut.retry.intercept;

import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.retry.annotation.Bulkhead;

import java.time.Duration;

/**
 * What the {@link Bulkhead} annotation of a method says, kept by the method.
 *
 * @param name The name of the bulkhead, empty where the method has its own
 * @param maxConcurrent How many calls run at the same time, or {@link #NONE} without the annotation
 * @param maxWaitNanos How long a call waits for a place
 * @author Graeme Rocher
 * @since 5.4.0
 */
@Internal
record BulkheadPlan(String name, int maxConcurrent, long maxWaitNanos) {
    static final int NONE = -1;
    private static final String MAX_CONCURRENT = "maxConcurrent";
    private static final String MAX_WAIT = "maxWait";

    /**
     * @param method A method
     * @param conversionService The conversion service
     * @return What its annotation says
     * @throws IllegalStateException where the annotation has a value that cannot be read, or an expression
     */
    static BulkheadPlan of(ExecutableMethod<?, ?> method, ConversionService conversionService) {
        AnnotationValue<Bulkhead> bulkhead = method.getAnnotation(Bulkhead.class);
        if (bulkhead == null) {
            return new BulkheadPlan("", NONE, 0);
        }
        String user = user(method);
        if (bulkhead.hasEvaluatedExpressions()) {
            throw new IllegalStateException(user + ": a bulkhead is shared by its callers and takes no expression, which can say"
                + " something else for each call: use a value or a placeholder, as in ${bulkhead.limit}");
        }
        // each value is read as it is written: one that cannot be read is an error, and never the default
        String written = bulkhead.stringValue(MAX_CONCURRENT).orElse("10");
        int maxConcurrent = conversionService.convert(written, Integer.class).orElse(0);
        if (maxConcurrent < 1) {
            throw new IllegalStateException(user + ": maxConcurrent is [" + written + "] and must be a number of at least 1");
        }
        written = bulkhead.stringValue(MAX_WAIT).orElse("0s");
        Duration maxWait = conversionService.convert(written, Duration.class).orElse(null);
        if (maxWait == null || maxWait.isNegative()) {
            throw new IllegalStateException(user + ": maxWait is [" + written
                + "] and must be a time, which is written as 2s or 500ms");
        }
        return new BulkheadPlan(bulkhead.stringValue("name").orElse(""), maxConcurrent, maxWait.toNanos());
    }

    /**
     * @param other Another plan
     * @return Whether it is one of the same bulkhead
     */
    boolean isSameBulkhead(BulkheadPlan other) {
        return maxConcurrent == other.maxConcurrent && name.equals(other.name);
    }

    /**
     * @param method A method
     * @return How a message names the annotation of the method
     */
    static String user(ExecutableMethod<?, ?> method) {
        return "@Bulkhead of " + method.getDeclaringType().getName() + "#" + method.getMethodName();
    }
}
