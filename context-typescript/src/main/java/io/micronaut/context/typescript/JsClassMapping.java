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

import io.micronaut.context.polyglot.TargetTypeMapping;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.reflect.ReflectionUtils;
import org.graalvm.polyglot.Value;

/**
 * How an object of a class written in TypeScript becomes the Java type the build wrote for the class, for a class
 * the run time can tell the objects of. The build writes one for every exported class whose objects are data.
 *
 * <p>A Java method that declares the Java type is handed it by the mapping of that type. This one also serves a
 * Java method that declares no more than {@code Object}, such as a generic one: the object is known by its class,
 * and arrives as the Java type of the class and not as a view of the JavaScript object.</p>
 *
 * @param <T> The Java type of the class
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsClassMapping<T> extends TargetTypeMapping<T> {

    /**
     * @param value A value of the event loop the calling thread runs
     * @return Whether it is an object of the class, or of a class that extends it
     */
    boolean isInstance(Value value);

    /**
     * The classes this class extends that were compiled before it, as those of an application are before its tests.
     * The Java type of such a class was written without knowing this one, so the run time is told: where one of
     * them is declared and the object is of this class, Java is handed the Java type of this class.
     *
     * @return The Java types of those classes, none by default
     */
    default Class<?>[] extendedBefore() {
        return ReflectionUtils.EMPTY_CLASS_ARRAY;
    }
}
