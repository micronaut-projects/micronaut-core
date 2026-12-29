/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.inject.annotation;

import io.micronaut.core.annotation.Internal;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A reference class writer counter.
 * @author Denis Stepanov
 * @since 4.3.0
 */
@Internal
public class EvaluatedExpressionReferenceCounter {

    public static final String EXPR_SUFFIX = "$Expr";

    private static final Map<Object, Map<String, Integer>> CLASS_NAME_INDEXES = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Provides next expression index for passed class name. In general indexes are needed only
     * to make names of generated expression classes unique and avoid conflicts in cases when
     * multiple expressions are defined in the same class. Every compilation counts from 0. On each invocation with the same
     * argument this method will return value incremented by 1. On first invocation it will return 0
     *
     * @param compilation the object identifying the compilation, held weakly
     * @param className name of class owning evaluated expression
     * @return next index
     */
    public static Integer nextIndex(Object compilation, String className) {
        return CLASS_NAME_INDEXES.computeIfAbsent(compilation, key -> new ConcurrentHashMap<>()).merge(className, 0, (index, first) -> index + 1);
    }

}
