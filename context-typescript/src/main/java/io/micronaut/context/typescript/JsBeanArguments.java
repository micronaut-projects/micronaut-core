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
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArrayUtils;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;

/**
 * Argument preparation, marshalling, result conversion, and loop-ownership checks for {@link JsBean}.
 */
@Internal
final class JsBeanArguments {

    private JsBeanArguments() {
    }

    static @Nullable Object[] spread(@Nullable Object[] arguments) {
        int fixed = arguments.length - 1;
        @Nullable Object[] rest = switch (arguments[fixed]) {
            case null -> ArrayUtils.EMPTY_OBJECT_ARRAY;
            case Collection<?> values -> values.toArray();
            case Object[] values -> values;
            case int[] values -> Arrays.stream(values).boxed().toArray();
            case long[] values -> Arrays.stream(values).boxed().toArray();
            case double[] values -> Arrays.stream(values).boxed().toArray();
            case Object value -> new Object[] {value};
        };
        @Nullable Object[] spread = Arrays.copyOf(arguments, fixed + rest.length, Object[].class);
        System.arraycopy(rest, 0, spread, fixed, rest.length);
        return spread;
    }

    static @Nullable Object copied(@Nullable Object value) {
        return value == null ? null : new Copied(value, null);
    }

    static @Nullable Object copied(@Nullable Object value, String plan) {
        return value == null ? null : new Copied(value, plan);
    }

    static Object orDefault(@Nullable Object value) {
        // a field that was not injected holds null, whatever the description declares
        //noinspection ConstantValue
        return value == null || value instanceof JsBlockingMethods blocking && blocking.target() == null ? Absent.ABSENT : value;
    }

    static @Nullable Object asJava(@Nullable Object value) {
        return value == null ? null : new Kept(value);
    }

    static @Nullable Object unwrapCopied(@Nullable Object argument) {
        return argument instanceof Copied copied ? copied.value() : argument;
    }

    // The loop of the object an argument is or holds, if it is or holds one that JavaScript created on a loop
    static @Nullable JsEventLoop ownerOf(@Nullable Object argument, int depth) {
        if (argument instanceof JsBeanHolder given) {
            JsBean bean = given.micronautJsBean();
            return bean.objectOnly ? bean.home.get() : null;
        }
        if (argument instanceof Copied marked) {
            return ownerOf(marked.value(), depth);
        }
        if (depth > 4) {
            return null;
        }
        if (argument instanceof Optional<?> optional) {
            return ownerOf(optional.orElse(null), depth + 1);
        }
        Collection<?> held = argument instanceof Collection<?> collection ? collection
            : argument instanceof Map<?, ?> map ? map.values() : List.of();
        for (Object element : held) {
            JsEventLoop owner = ownerOf(element, depth + 1);
            if (owner != null) {
                return owner;
            }
        }
        return null;
    }

    // The arguments of a call as the loop is given them
    static @Nullable Object[] prepared(JsEventLoop loop, String exportName, String method, Object[] arguments) {
        @Nullable Object[] given = arguments;
        boolean copied = false;
        for (int i = 0; i < arguments.length; i++) {
            Object argument = arguments[i];
            if (argument instanceof Value value && !loop.context().equals(value.getContext()) && !value.isHostObject() && !isScalar(value)) {
                throw new IllegalArgumentException("A JavaScript object does not leave its event loop: an argument of [" + exportName + "." + method
                    + "] belongs to another loop. Pass a Java object, or copy the data");
            }
            if (argument instanceof JsBeanHolder || argument instanceof JsDataObject || argument instanceof Copied || argument instanceof JsError
                || argument instanceof JsEnum || argument instanceof Kept || argument == Absent.ABSENT) {
                if (!copied) {
                    given = arguments.clone();
                    copied = true;
                }
                given[i] = onLoop(loop, argument);
            }
        }
        return given;
    }

    // The Java object of a TypeScript class is given to JavaScript as the object of the same loop behind it, and data
    // as a copy made on the loop
    static @Nullable Object onLoop(JsEventLoop loop, @Nullable Object value) {
        if (value instanceof Kept kept) {
            return kept.value();
        }
        if (value instanceof JsBeanHolder holder) {
            return holder.micronautJsBean().on(loop);
        }
        if (value == Absent.ABSENT) {
            return loop.undefined();
        }
        if (value instanceof Copied marked) {
            String plan = marked.plan();
            return plan == null ? JsConversions.copyToJs(loop, marked.value()) : JsConversions.copyToJs(loop, marked.value(), plan);
        }
        return JsConversions.toJs(loop, value);
    }

    // What the class is given for a Java object it is injected with
    @SuppressWarnings("ConstantValue") // a field that was not injected holds null, whatever the description declares
    static @Nullable Object given(JsEventLoop loop, @Nullable Object dependency) {
        if (dependency instanceof JsBlockingMethods blocking) {
            return blocking.target() == null ? null : loop.blockingView(blocking); // NOSONAR a field that was not injected holds null
        }
        return onLoop(loop, dependency);
    }

    // The parameters of the overload a call goes to: the one that takes as many arguments as were given, or else the
    // first whose defaults or rest parameter take them. The engine then chooses the Java method by what it is given.
    static Argument<?>[] parametersFor(List<Argument<?>[]> overloads, int given) {
        Argument<?>[] fits = null;
        for (Argument<?>[] parameters : overloads) {
            if (parameters.length == given) {
                return parameters;
            }
            if (fits == null && takes(parameters, given)) {
                fits = parameters;
            }
        }
        return fits != null ? fits : overloads.get(0);
    }

    // The arguments of a call as the Java method takes them: it has one parameter for what a rest parameter takes, and
    // takes every argument
    static Object[] passed(JsEventLoop loop, Value[] given, Argument<?>[] parameters) {
        int count = parameters.length;
        boolean collects = collects(parameters);
        int fixed = collects ? count - 1 : count;
        if (!takes(parameters, given.length)) {
            return given;
        }
        if (given.length == count) {
            Value value = collects ? given[count - 1] : null;
            if (value == null || value.isNull() || value.hasArrayElements() || value.isHostObject()) {
                return given;
            }
        }
        // what TypeScript leaves out is null to Java, for which the method uses its default
        Object[] passed = new Object[count];
        System.arraycopy(given, 0, passed, 0, Math.min(given.length, fixed));
        if (collects) {
            Value rest = loop.newArray();
            for (int i = fixed; i < given.length; i++) {
                rest.setArrayElement((long) i - fixed, given[i]);
            }
            passed[fixed] = rest;
        }
        return passed;
    }

    // A converter may give null, which the neutral interface does not say
    static <T> PolyglotValueConverter<T> converter(Class<T> type) {
        return value -> convert(value, type);
    }

    static <T> @Nullable T convert(Value value, Class<T> type) {
        if (value.isNull()) {
            return null;
        }
        if (value.isHostObject() && type.isInstance(value.asHostObject())) {
            return type.cast(value.asHostObject());
        }
        return value.as(type);
    }

    // What a caller on another thread may be handed: Java's own values, never a view of a JavaScript object
    static <T> @Nullable T leaving(@Nullable T result, String exportName, String method) {
        if (result == null || result instanceof String || result instanceof Number || result instanceof Boolean || result instanceof Character) {
            return result;
        }
        Value guest = Value.asValue(result);
        if (guest.isHostObject() || isScalar(guest) || JsFunctions.isCarried(guest)) {
            // a function made the Java object of a functional interface carries its calls to its loop
            return result;
        }
        throw new IllegalStateException("A JavaScript object does not leave its event loop: [" + exportName + "." + method
            + "] returned one to a thread that is no event loop. Return a Java object or a value, or call it from an event loop");
    }

    static boolean isScalar(Value value) {
        return value.isNull() || value.isString() || value.isNumber() || value.isBoolean();
    }

    static RuntimeException rethrow(CompletionException e) {
        Throwable cause = JsEventLoop.unwrap(e);
        if (cause instanceof RuntimeException runtime) {
            return runtime;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        // a checked exception of Java, which the caller is thrown as the caller on the loop is
        throw JsExceptions.sneak(cause);
    }

    // Whether the last parameter of a method is the one a rest parameter of TypeScript is
    private static boolean collects(Argument<?>[] parameters) {
        Argument<?> last = parameters.length == 0 ? null : parameters[parameters.length - 1];
        return last != null && !last.isNullable() && (last.getType().isArray() || Collection.class.isAssignableFrom(last.getType()));
    }

    // Whether a method takes a number of arguments: those it does not take are what TypeScript left out, which have
    // defaults, and those beyond its parameters are what a rest parameter takes
    private static boolean takes(Argument<?>[] parameters, int given) {
        int count = parameters.length;
        boolean collects = collects(parameters);
        int fixed = collects ? count - 1 : count;
        return !(given < fixed && !parameters[given].isNullable() || given > count && !collects);
    }

    /**
     * An argument to be copied with what it holds.
     *
     * @param value The argument
     * @param plan How it is copied where the declared type says more than the value, or null
     */
    private record Copied(Object value, @Nullable String plan) {
    }

    // What stands for an argument Java does not have, of a parameter that has a default value
    private enum Absent {
        ABSENT
    }

    /**
     * An argument to be handed over as the Java object it is.
     *
     * @param value The argument
     */
    private record Kept(Object value) {
    }
}
