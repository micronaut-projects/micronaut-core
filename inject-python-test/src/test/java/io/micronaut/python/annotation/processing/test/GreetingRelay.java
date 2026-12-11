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
package io.micronaut.python.annotation.processing.test;

import java.time.DayOfWeek;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Java code a compiled route hands a Python object to: static helpers and a constructor that call it back.
 */
public final class GreetingRelay {

    private static final List<PooledGreeting> REGISTERED = new CopyOnWriteArrayList<>();

    private final String text;

    public GreetingRelay(Object value) {
        this.text = value.toString();
    }

    public static String relay(PooledGreeting greeting, String name) {
        return greeting.greet(name);
    }

    public static String relayFirst(List<PooledGreeting> greetings, String name) {
        return greetings.get(0).greet(name);
    }

    /**
     * @param days The days, read as the Java type the parameter declares
     * @return The name of the first day of the first list
     */
    public static String firstDay(List<List<DayOfWeek>> days) {
        DayOfWeek day = days.get(0).get(0);
        return day.name();
    }

    /**
     * @return The greetings registered with the relay, which may be Python beans
     */
    public static List<PooledGreeting> registered() {
        return REGISTERED;
    }

    public String text() {
        return text;
    }
}
