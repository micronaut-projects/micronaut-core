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

/**
 * Takes a callback that returns nothing, as the handler of an event is taken.
 */
public final class Callbacks {

    private Callbacks() {
    }

    /**
     * @param callback Called on the calling thread
     */
    public static void now(Runnable callback) {
        callback.run();
    }

    /**
     * @param callback Called on a thread of its own, which is no event loop
     */
    public static void elsewhere(Runnable callback) {
        Thread.ofPlatform().start(callback);
    }

    /**
     * One of two methods whose callbacks both return nothing, and take a different number of parameters.
     *
     * @param callback A callback of no parameter
     * @return Which method ran it
     */
    public static String voids(Runnable callback) {
        callback.run();
        return "runnable";
    }

    /**
     * @param callback A callback of one parameter
     * @return Which method ran it
     */
    public static String voids(java.util.function.Consumer<String> callback) {
        callback.accept("given");
        return "consumer";
    }
}
