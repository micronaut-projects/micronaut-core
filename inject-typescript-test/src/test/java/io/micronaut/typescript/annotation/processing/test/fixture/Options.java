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

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A Java class whose overloads take a map or a function, which the run time tells apart.
 */
public final class Options {

    private Options() {
    }

    /**
     * @param values Values by name
     * @return What the overload of a map made of them
     */
    public static String read(Map<String, Object> values) {
        return "map " + new TreeMap<>(values);
    }

    /**
     * @param lookup What gives a value by its name
     * @return What the overload of a function made of it
     */
    public static String read(Function<String, Object> lookup) {
        return "function " + lookup.apply("size");
    }

    /**
     * @param values Values by name
     * @return What the overload of a map made of them
     */
    public static String accept(Map<String, Object> values) {
        return "map " + values.size();
    }

    /**
     * @param check What accepts a text
     * @return What the overload of a functional interface made of it
     */
    public static String accept(Parsing.Check check) {
        return "check " + check.accepts("abc");
    }

    /**
     * @param name A name
     * @param values Values by name
     * @return What the overload of a map made of them
     */
    public static String find(String name, Map<String, Object> values) {
        return name + " map " + new TreeMap<>(values);
    }

    /**
     * @param name A name
     * @param type The type of what is found
     * @param <T> The type of what is found
     * @return What the overload of a class found: the type itself
     */
    public static <T> Optional<Class<T>> find(String name, Class<T> type) {
        return Optional.of(type);
    }

    /**
     * @param bean What gives a bean
     * @param method A method of it
     * @return What the overload of a supplier made of them
     */
    public static String bean(Supplier<Object> bean, String method) {
        return "supplier " + bean.get() + " " + method;
    }

    /**
     * @param bean A bean
     * @param method A method of it
     * @return What the overload of an object made of them
     */
    public static String bean(Object bean, String method) {
        return "object " + method;
    }

    /**
     * @param beanType The type of a bean
     * @param method A method of it
     * @return What the overload of a class made of them
     */
    public static String bean(Class<?> beanType, String method) {
        return "class " + beanType.getName() + " " + method;
    }

    /**
     * @param given What gives an object for another
     * @return What the overload of a function made of it
     */
    public static String type(Function<Object, Object> given) {
        return "function " + given.apply("a");
    }

    /**
     * @param type A type
     * @return What the overload of a class made of it
     */
    public static String type(Class<?> type) {
        return "class " + type.getName();
    }
}
