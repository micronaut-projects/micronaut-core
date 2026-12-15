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
package io.micronaut.python.annotation.processing.test.collections;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Java code a Python bean hands a collection of {@link Greeter} beans to, which calls each element as a {@link Greeter}.
 */
public final class GreeterRelay {

    private GreeterRelay() {
    }

    public static String relayFirst(List<Greeter> greeters, String name) {
        return greeters.get(0).greet(name);
    }

    public static String relayAll(Collection<Greeter> greeters, String name) {
        List<String> greetings = new ArrayList<>();
        for (Greeter greeter : greeters) {
            greetings.add(greeter.greet(name));
        }
        greetings.sort(null);
        return String.join(",", greetings);
    }

    public static String relayMap(Map<String, Greeter> greeters, String name) {
        return relayAll(greeters.values(), name);
    }
}
