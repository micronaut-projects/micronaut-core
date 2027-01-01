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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import org.graalvm.polyglot.Value;

/**
 * Tells the run time which Java exception stands for the errors of one TypeScript class. The build writes one, as a
 * bean, for every exported class that extends {@code Error}, so that an error thrown in JavaScript reaches Java as
 * the generated type of its class without a class being looked up by its name.
 *
 * @param <T> The generated Java exception
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsExceptionMapping<T extends JsError> extends JsClassMapping<T> {

    /**
     * @param error What was thrown. To be called on the thread of the loop it belongs to.
     * @return Whether it is an object of the class, or of a class that extends it
     */
    @Override
    boolean isInstance(Value error);
}
