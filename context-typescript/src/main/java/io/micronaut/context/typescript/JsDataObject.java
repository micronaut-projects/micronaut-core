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
 * Implemented by the Java type generated for a TypeScript class whose objects are data. Such a Java object holds a
 * copy of the properties of a JavaScript object. It is what leaves an event loop in place of that object, and what a
 * JavaScript object is created from on the loop it is handed to.
 *
 * <p>Both directions are written by the build, which knows the type of every property: the generated type has a
 * static {@code fromPolyglotValue(Value)} that reads a JavaScript object into a new Java object, and implements
 * {@link #asPolyglotValue(JsEventLoop)}.</p>
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsDataObject {

    /**
     * Creates the JavaScript object that stands for this object on a loop: an object of the class, created by its
     * constructor from the properties the parameters name, with the remaining properties assigned. To be called on
     * the loop's thread.
     *
     * @param loop The loop
     * @return A new object of the class, which belongs to the loop
     */
    Value asPolyglotValue(JsEventLoop loop);

    /**
     * Reads what a JavaScript object of the class holds now into this object: the properties that can be assigned,
     * and the private fields this object keeps. A method of the class that Java calls runs on a JavaScript object
     * created from this one, and what the method assigned is read back here when it has returned. To be called on
     * the thread of the loop the JavaScript object belongs to.
     *
     * @param object A JavaScript object of the class
     * @param assigned The properties to read. Any other keeps what this object holds, which may be newer than what
     *     the JavaScript object does.
     */
    default void readPolyglotValue(Value object, JsAssignedProperties assigned) {
        // a type that has no methods has nothing that changes it
    }
}
