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
package io.micronaut.context.typescript;

import io.micronaut.context.BeanContext;
import io.micronaut.context.condition.Condition;
import io.micronaut.context.condition.ConditionContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Introspected;

import java.io.IOException;

/**
 * Whether an application runs TypeScript: it has a bean written in TypeScript, or test files written in TypeScript
 * that the build listed. A project whose only TypeScript is its test files has no bean of it, and its tests still
 * need the run time.
 */
@Introspected
@Internal
public final class JsRuntimeCondition implements Condition {

    /**
     * The resource that lists the modules of the test files written against Vitest, which the build writes where a
     * compilation has any.
     */
    public static final String TEST_FILES = "META-INF/micronaut/typescript/test.files";

    @Override
    public boolean matches(ConditionContext context) {
        BeanContext beanContext = context.getBeanContext();
        if (beanContext.containsBean(JsBeanHolder.class) || hasTestFiles(beanContext.getClassLoader())) {
            return true;
        }
        context.fail("No bean of type [" + JsBeanHolder.class.getName() + "] present within context, and no test file written in TypeScript");
        return false;
    }

    // asked of every entry of the class path, as the modules are read, and not of the first alone
    private static boolean hasTestFiles(ClassLoader classLoader) {
        try {
            return classLoader.getResources(TEST_FILES).hasMoreElements();
        } catch (IOException e) {
            return false;
        }
    }
}
