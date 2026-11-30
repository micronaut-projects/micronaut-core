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
package io.micronaut.typescript.typings.members;

/**
 * Takes functional interfaces whose single abstract method is inherited, or the one that is left.
 */
public class TakesFunctions {

    /**
     * @param upper A function
     * @return What it returns
     */
    public static String upper(Upper upper) {
        return upper.apply("a");
    }

    /**
     * @param defaulted A function
     * @return What it returns
     */
    public static String repeated(Defaulted defaulted) {
        return defaulted.repeat(2);
    }

    /**
     * @param overloaded What no function implements
     * @return What it returns
     */
    public static String overloaded(Overloaded overloaded) {
        return overloaded.apply("a");
    }

    /**
     * @param both What no function implements either, since its two methods come from two interfaces
     * @return What it returns
     */
    public static String inheritsBoth(InheritsBoth both) {
        return both.apply(1);
    }
}
