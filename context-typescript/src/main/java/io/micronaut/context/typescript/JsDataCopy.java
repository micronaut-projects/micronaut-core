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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The Java copy of an object of a data class, made by JavaScript. Java reading each property of a JavaScript object
 * enters the JavaScript context once a property; a function of JavaScript that calls the constructor of the Java type
 * once, with every property, makes the copy where a call into Java costs little. The build writes the function,
 * beside the copy Java makes itself, and the generated {@code fromPolyglotValue} asks it first.
 *
 * <p>The function is evaluated once on each event loop. It is given the class of JavaScript, the Java type and the
 * converters of the properties it does not convert itself, and returns the copy, or {@code null} for anything that
 * is not an object of exactly that class, which the generated code then converts as before.</p>
 */
@Internal
@UsedByGeneratedCode
public final class JsDataCopy {

    private final String module;
    private final String exportName;
    private final Class<?> javaType;
    private final String source;
    private final Class<?>[] nested;
    private final PolyglotValueConverter<?>[] converters;
    // The function as one source, which every loop evaluates: the engine finds by it what it compiled for another
    // loop. Built when first evaluated; two loops that start at once may build one each, which are equal.
    private final AtomicReference<org.graalvm.polyglot.@Nullable Source> compiled = new AtomicReference<>();

    /**
     * @param module The absolute path of the module of the class
     * @param exportName The name the class is exported with
     * @param javaType The generated Java type of the class
     * @param source The function, which takes the class, the Java type, the Java types of the data it copies by their
     *     own functions and the converters, and returns the function that copies
     * @param nested The Java types of data classes whose objects the function copies by their own functions
     * @param converters The converters the function calls for the properties it does not convert itself
     */
    public JsDataCopy(String module, String exportName, Class<?> javaType, String source, Class<?>[] nested, PolyglotValueConverter<?>... converters) {
        this.module = module;
        this.exportName = exportName;
        this.javaType = javaType;
        this.source = source;
        this.nested = nested;
        this.converters = converters;
    }

    /**
     * Makes the Java copy of a value in JavaScript.
     *
     * @param value A value of the loop the calling thread runs
     * @return The Java copy of the value, or {@code null} where it is not an object of exactly the class, or the
     *     thread runs no loop
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    public @Nullable Object copy(Value value) {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            return null;
        }
        Value copied = loop.dataCopy(this).execute(value);
        return copied.isHostObject() ? copied.asHostObject() : null;
    }

    /**
     * The function of this class, which the function of another data class calls for a property of this one, on the
     * loop it runs.
     *
     * @return The function that copies an object of this class, for the loop of the calling thread
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    public Value function() {
        return requireLoop().dataCopy(this);
    }

    /**
     * Evaluates the function on a loop.
     *
     * @param loop The loop the function is evaluated on
     * @return The function that copies, for the loop
     */
    Value evaluate(JsEventLoop loop) {
        Object[] arguments = new Object[3 + converters.length];
        arguments[0] = loop.exported(module, exportName);
        arguments[1] = javaType;
        arguments[2] = nested;
        System.arraycopy(converters, 0, arguments, 3, converters.length);
        org.graalvm.polyglot.Source function = compiled.get();
        if (function == null) {
            function = org.graalvm.polyglot.Source.newBuilder("js", source, "micronaut:data-copy/" + module + "#" + exportName).buildLiteral();
            compiled.set(function);
        }
        return loop.eval(function).execute(arguments);
    }

    /**
     * What the function shares with those of the other data classes, for the function to call as it is evaluated.
     *
     * @return The parts {@link JsScript#DATA_COPIES} makes for this class, on the loop of the calling thread
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    public Value parts() {
        return requireLoop().dataCopyParts().execute(this, nested);
    }

    /**
     * @return Whether a class compiled after this one extends it, as one of an application extends one of a library
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    public boolean isExtendedLater() {
        return requireLoop().isExtendedLater(javaType);
    }

    private static JsEventLoop requireLoop() {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            throw new IllegalStateException("A JavaScript object is copied on its event loop");
        }
        return loop;
    }

    // The lists a function makes. A parameter that says String takes a string of JavaScript as it is, where the
    // parameter of List.add says Object: for each value handed to an Object the engine wraps the value and asks the
    // mapping that decides what a value of JavaScript becomes there, which cost more than the call. And List.add
    // has two forms, between which the engine chooses by asking the mappings again, for a Java object as well: a
    // list that is filled by a method of one form is not asked.

    /**
     * @return The class of JavaScript this copies the objects of, on the loop of the calling thread: what the function
     *     of a class that holds one compares the object with
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    public Value type() {
        return requireLoop().exported(module, exportName);
    }

    /**
     * The list of strings of an object that one call makes with what it holds.
     *
     * @param size How many strings the list has, or a negative number where there is no list
     * @param first The first string, where there is one
     * @param second The second
     * @param third The third
     * @param fourth The fourth
     * @param longer The list, where it has more than four
     * @return The list
     */
    public static @Nullable List<@Nullable String> stringList(int size, @Nullable String first, @Nullable String second, @Nullable String third, @Nullable String fourth,
                                                             @Nullable ArrayList<@Nullable String> longer) {
        if (size < 0) {
            return null;
        }
        if (longer != null) {
            return longer;
        }
        List<@Nullable String> list = new ArrayList<>(size);
        if (size > 0) {
            list.add(first);
        }
        if (size > 1) {
            list.add(second);
        }
        if (size > 2) {
            list.add(third);
        }
        if (size > 3) {
            list.add(fourth);
        }
        return list;
    }

    /**
     * @param first The string
     * @return A list of it
     */
    public List<@Nullable String> strings1(@Nullable String first) {
        List<@Nullable String> list = new ArrayList<>(1);
        list.add(first);
        return list;
    }

    /**
     * @param first The first string
     * @param second The second
     * @return A list of them
     */
    public List<@Nullable String> strings2(@Nullable String first, @Nullable String second) {
        List<@Nullable String> list = new ArrayList<>(2);
        list.add(first);
        list.add(second);
        return list;
    }

    /**
     * @param first The first string
     * @param second The second
     * @param third The third
     * @return A list of them
     */
    public List<@Nullable String> strings3(@Nullable String first, @Nullable String second, @Nullable String third) {
        List<@Nullable String> list = new ArrayList<>(3);
        list.add(first);
        list.add(second);
        list.add(third);
        return list;
    }

    /**
     * @param first The first string
     * @param second The second
     * @param third The third
     * @param fourth The fourth
     * @return A list of them
     */
    public List<@Nullable String> strings4(@Nullable String first, @Nullable String second, @Nullable String third, @Nullable String fourth) {
        List<@Nullable String> list = new ArrayList<>(4);
        list.add(first);
        list.add(second);
        list.add(third);
        list.add(fourth);
        return list;
    }

    /**
     * @param size How many strings the list will have
     * @return A list to put them into, one at a time
     */
    public Strings strings(int size) {
        return new Strings(size);
    }

    /**
     * @param size How many objects the list will have
     * @return A list to put the Java copies of data into, one at a time
     */
    public Copies copies(int size) {
        return new Copies(size);
    }

    /**
     * A list of the Java copies of data that a function of JavaScript fills.
     */
    public static final class Copies extends ArrayList<@Nullable Object> {

        Copies(int size) {
            super(size);
        }

        /**
         * @param value The next Java object
         */
        public void put(@Nullable Object value) {
            add(value);
        }
    }

    /**
     * A list of strings that a function of JavaScript fills.
     */
    public static final class Strings extends ArrayList<@Nullable String> {

        Strings(int size) {
            super(size);
        }

        /**
         * @param value The next string
         */
        public void put(@Nullable String value) {
            add(value);
        }
    }
}
