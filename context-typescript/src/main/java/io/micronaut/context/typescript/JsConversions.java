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
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.convert.ConversionService;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.jspecify.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;

/**
 * What the generated Java types call to copy values between Java and JavaScript at the edge of an event loop, so
 * that no JavaScript object leaves its loop and Java is never left holding a view of one.
 *
 * <p>The build decides how a value is converted from the type it is declared with, and writes the conversion into
 * the generated type: a property or a result that is data calls the {@code fromPolyglotValue} of its Java type, and
 * a list, a set, a map or an optional is given the converter of what it holds. Nothing here looks a type up. Every
 * method runs on the thread of the loop the JavaScript value belongs to.</p>
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public final class JsConversions {

    /** Converts a string. */
    public static final PolyglotValueConverter<String> STRING = value -> isNull(value) ? null : value.asString();

    /** Converts a number that is an {@code int}. */
    public static final PolyglotValueConverter<Integer> INTEGER = value -> isNull(value) ? null : value.asInt();

    /** Converts a number that is a {@code long}. */
    public static final PolyglotValueConverter<Long> LONG = value -> isNull(value) ? null : value.asLong();

    /** Converts a number. */
    public static final PolyglotValueConverter<Double> DOUBLE = value -> isNull(value) ? null : value.asDouble();

    /** Converts a boolean. */
    public static final PolyglotValueConverter<Boolean> BOOLEAN = value -> isNull(value) ? null : value.asBoolean();

    /**
     * Converts a value the build knows no type of: a Java object passed through JavaScript as it is, an array as a
     * list and a map or a plain object as a map, each with what it holds copied the same way, and any other value as
     * GraalJS converts it.
     */
    public static final PolyglotValueConverter<Object> ANY = JsConversions::any;
    // the types of the HTTP server a web Response is made a value of, by name: an application may have no server
    private static final Set<String> RESPONSE_TYPES = Set.of("io.micronaut.http.HttpResponse", "io.micronaut.http.MutableHttpResponse");

    private static final String PLAIN_OBJECT = "Object";
    // the plans the generated types name, each parsed once
    private static final Map<String, CopyPlan> PLANS = new java.util.concurrent.ConcurrentHashMap<>();

    private JsConversions() {
    }

    /**
     * @param value A value, or {@code null} for a member an object does not have
     * @return Whether there is no value: {@code null} or {@code undefined}
     */
    public static boolean isNull(@Nullable Value value) {
        return value == null || value.isNull();
    }

    /**
     * @param value A value
     * @param type A Java type
     * @return The Java object of the type that passed through JavaScript as it is, or {@code null} if the value is
     *     anything else
     */
    public static @Nullable Object hostObject(Value value, Class<?> type) {
        if (value.isHostObject()) {
            Object host = value.asHostObject();
            if (type.isInstance(host)) {
                return host;
            }
        }
        // the Java object that TypeScript was given a view of
        return value.isProxyObject() && value.asProxyObject() instanceof JsBlockingView view && type.isInstance(view.target()) ? view.target() : null;
    }

    /**
     * @param value A value of the loop the calling thread runs
     * @param type A Java type
     * @return The Java object of the type that the value is or stands for: one that passed through JavaScript as it
     *     is, the bean whose JavaScript object the value is, or what Java was handed for the object before. Null if
     *     the value has no such Java object yet.
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    public static @Nullable Object javaObject(Value value, Class<?> type) {
        Object host = hostObject(value, type);
        if (host != null) {
            return host;
        }
        JsEventLoop loop = JsEventLoop.current();
        Object known = loop == null || !JsEventLoop.isObject(value) ? null : loop.javaObjectOf(value);
        return type.isInstance(known) ? known : null;
    }

    /**
     * @param type A class of the loop the calling thread runs
     * @param module The absolute path of a module
     * @param exportName The name a class is exported with
     * @return Whether it is that class
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    public static boolean isClass(Value type, String module, String exportName) {
        JsEventLoop loop = JsEventLoop.current();
        return loop != null && loop.exported(module, exportName).equals(type);
    }

    /**
     * @param arguments An array of JavaScript
     * @param index The position of an argument
     * @param type The Java type a constructor takes there
     * @return The argument as that type, or nothing if the array has no such argument
     */
    public static @Nullable Object argument(Value arguments, int index, Class<?> type) {
        if (index >= arguments.getArraySize()) {
            return type.isPrimitive() ? arguments.getContext().asValue(0).as(type) : null;
        }
        Value argument = arguments.getArrayElement(index);
        return argument.isNull() && !type.isPrimitive() ? null : argument.as(type);
    }

    /**
     * Converts an object of a class the build cannot create a Java object for, as the engine converts it.
     *
     * @param value The value
     * @param type The Java type
     * @param <T> The Java type
     * @return The converted value
     */
    public static <T> T asType(Value value, Class<T> type) {
        return value.as(type);
    }

    /**
     * @param value A value of the loop the calling thread runs
     * @param module The absolute path of a module
     * @param exportName The name a class is exported with
     * @return Whether the value is an object of that class, or of a class that extends it
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    public static boolean isInstance(Value value, String module, String exportName) {
        JsEventLoop loop = JsEventLoop.current();
        return loop != null && loop.isInstance(value, module, exportName);
    }

    /**
     * Converts an object of a class that extends a class compiled before it, as a class of the tests extends one of
     * the application. The Java type of the class that is extended was written without knowing the other, so it asks.
     *
     * @param value A value of the loop the calling thread runs
     * @param type The Java type of a class
     * @return The Java type of the class that extends it and that the object is of, or null if it is of none
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    public static @Nullable Object laterSubclass(Value value, Class<?> type) {
        JsEventLoop loop = JsEventLoop.current();
        return loop == null ? null : loop.laterSubclass(value, type);
    }

    /**
     * @param value A number, or nothing
     * @return The number, zero for nothing
     */
    public static int asInt(@Nullable Value value) {
        return value == null || value.isNull() ? 0 : value.asInt();
    }

    /**
     * @param value A number, or nothing
     * @return The number, zero for nothing
     */
    public static long asLong(@Nullable Value value) {
        return value == null || value.isNull() ? 0 : value.asLong();
    }

    /**
     * @param value A number, or nothing
     * @return The number, zero for nothing
     */
    public static double asDouble(@Nullable Value value) {
        return value == null || value.isNull() ? 0 : value.asDouble();
    }

    /**
     * @param value A number, or nothing
     * @return The number, zero for nothing
     */
    public static float asFloat(@Nullable Value value) {
        return value == null || value.isNull() ? 0 : value.asFloat();
    }

    /**
     * @param value A boolean, or nothing
     * @return The boolean, false for nothing
     */
    public static boolean asBoolean(@Nullable Value value) {
        return value != null && !value.isNull() && value.asBoolean();
    }

    /**
     * @param type A Java type the build has no conversion of its own for
     * @param <T> The Java type
     * @return A converter that hands on a Java object of the type that passed through JavaScript, reads the name of
     *     an enum constant, and otherwise converts as GraalJS does for a Java method that takes the type
     */
    public static <T> PolyglotValueConverter<T> of(Class<T> type) {
        // a route may answer with a Response of the Fetch standard, which is no Java object
        boolean response = RESPONSE_TYPES.contains(type.getName());
        return value -> {
            if (isNull(value)) {
                return null;
            }
            Object host = hostObject(value, type);
            if (host != null) {
                return type.cast(host);
            }
            Object answered = response ? JsResponses.of(value) : null;
            if (answered != null) {
                return type.cast(answered);
            }
            if (type.isEnum() && value.isString()) {
                return ConversionService.SHARED.convertRequired(value.asString(), type);
            }
            return value.as(type);
        };
    }

    /**
     * Finds the constant of the Java enum that stands for a member of an {@code enum} of TypeScript.
     *
     * @param value A string or a number, as JavaScript has the member, or the constant itself where it passed
     *     through JavaScript as it is
     * @param constants The constants of the enum
     * @param <T> The Java enum
     * @return The constant, or null for no value
     * @throws IllegalArgumentException If the value is that of no member
     */
    public static <T> @Nullable T enumOf(@Nullable Value value, T[] constants) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isHostObject()) {
            Object host = value.asHostObject();
            for (T constant : constants) {
                if (constant == host) {
                    return constant;
                }
            }
        } else if (value.isString()) {
            String text = value.asString();
            for (T constant : constants) {
                if (constant instanceof JsEnum member && text.equals(member.jsValue())) {
                    return constant;
                }
            }
        } else if (value.isNumber()) {
            double number = value.asDouble();
            for (T constant : constants) {
                if (constant instanceof JsEnum member && member.jsValue() instanceof Number known && known.doubleValue() == number) {
                    return constant;
                }
            }
        }
        throw new IllegalArgumentException("[" + value + "] is not the value of a member of the enum "
            + (constants.length == 0 ? "" : constants[0].getClass().getName()));
    }

    /**
     * Finds the constant of the Java enum that stands for a member of an {@code enum} of TypeScript, from text: a
     * variable of a URL, or a value of the configuration.
     *
     * @param text The value of the member as text, or the name of the constant
     * @param constants The constants of the enum
     * @param <T> The Java enum
     * @return The constant, or null if the text is neither
     */
    public static <T> @Nullable T enumOfText(@Nullable CharSequence text, T[] constants) {
        if (text == null) {
            return null;
        }
        String wanted = text.toString();
        for (T constant : constants) {
            if (constant instanceof JsEnum member && wanted.equals(String.valueOf(member.jsValue()))) {
                return constant;
            }
        }
        for (T constant : constants) {
            if (constant instanceof Enum<?> named && wanted.equals(named.name())) {
                return constant;
            }
        }
        return null;
    }

    /**
     * @param elements Converts an element
     * @param <T> The Java type of an element
     * @return A converter that copies an array, or anything that can be iterated, into a list. An element the
     *     converter gives null for is null in the list.
     */
    public static <T> PolyglotValueConverter<List<@Nullable T>> listOf(PolyglotValueConverter<T> elements) {
        return value -> isNull(value) ? null : copyElements(value, new ArrayList<>(), elements);
    }

    /**
     * @param elements Converts an element
     * @param <T> The Java type of an element
     * @return A converter that copies a set, an array, or anything that can be iterated, into a set that keeps the
     *     order. An element the converter gives null for is null in the set.
     */
    public static <T> PolyglotValueConverter<Set<@Nullable T>> setOf(PolyglotValueConverter<T> elements) {
        return value -> isNull(value) ? null : copyElements(value, new LinkedHashSet<>(), elements);
    }

    /**
     * @param keys Converts a key of a map of JavaScript. The keys of a plain object are its property names.
     * @param values Converts a value
     * @param <K> The Java type of a key
     * @param <V> The Java type of a value
     * @return A converter that copies a map of JavaScript, or a plain object, into a map that keeps the order. A key
     *     or a value the converter gives null for is null in the map.
     */
    @SuppressWarnings("unchecked")
    public static <K, V> PolyglotValueConverter<Map<@Nullable K, @Nullable V>> mapOf(PolyglotValueConverter<K> keys, PolyglotValueConverter<V> values) {
        return value -> {
            if (isNull(value)) {
                return null;
            }
            Object host = hostObject(value, Map.class);
            if (host != null) {
                Map<?, ?> given = (Map<?, ?>) host;
                if (!holdsValues(given.values())) {
                    return (Map<@Nullable K, @Nullable V>) host;
                }
                // a map of Java that TypeScript was handed with its data as objects of JavaScript
                Map<@Nullable K, @Nullable V> copy = new LinkedHashMap<>();
                given.forEach((key, held) -> copy.put((K) key, held instanceof Value object ? values.convert(object) : (V) JsBlockingView.javaObject(held)));
                return copy;
            }
            if (value.hasHashEntries()) {
                // a Map has members like any object, so it is read as a map first, into a copy that says what it was
                Map<@Nullable K, @Nullable V> copy = new JsKeyedMap<>();
                Value entries = value.getHashEntriesIterator();
                while (entries.hasIteratorNextElement()) {
                    Value entry = entries.getIteratorNextElement();
                    copy.put(keys.convert(entry.getArrayElement(0)), values.convert(entry.getArrayElement(1)));
                }
                return copy;
            }
            Map<@Nullable K, @Nullable V> copy = new LinkedHashMap<>();
            for (String key : value.getMemberKeys()) {
                copy.put((K) key, values.convert(value.getMember(key)));
            }
            return copy;
        };
    }

    /**
     * @param present Converts a value that is there
     * @param <T> The Java type of the value
     * @return A converter that gives an empty optional for {@code null} and {@code undefined}. An optional of Java
     *     is taken as the optional it is: a method that implements a Java method which returns one is declared to
     *     return one, and may as well return the value or {@code null}.
     */
    public static <T> PolyglotValueConverter<Optional<T>> optionalOf(PolyglotValueConverter<T> present) {
        return value -> {
            if (isNull(value)) {
                return Optional.empty();
            }
            if (value.isHostObject() && value.asHostObject() instanceof Optional<?> given) {
                return given.map(held -> present.convert(Value.asValue(held)));
            }
            return Optional.ofNullable(present.convert(value));
        };
    }

    @SuppressWarnings("unchecked")
    private static <T, C extends Collection<@Nullable T>> C copyElements(Value value, C copy, PolyglotValueConverter<T> elements) {
        if (value.isHostObject() && value.asHostObject() instanceof Collection<?> host) {
            // a Java collection that passed through JavaScript. Where TypeScript was handed it with its data as
            // objects of JavaScript, those are converted as the elements of an array are
            for (Object element : host) {
                copy.add(element instanceof Value object ? elements.convert(object) : (T) JsBlockingView.javaObject(element));
            }
        } else if (value.hasArrayElements()) {
            long size = value.getArraySize();
            for (long i = 0; i < size; i++) {
                copy.add(elements.convert(value.getArrayElement(i)));
            }
        } else if (value.hasIterator()) {
            Value iterator = value.getIterator();
            while (iterator.hasIteratorNextElement()) {
                copy.add(elements.convert(iterator.getIteratorNextElement()));
            }
        } else {
            throw new ClassCastException("Neither an array nor anything else that can be iterated: " + value);
        }
        return copy;
    }

    private static @Nullable Object any(@Nullable Value value) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isHostObject()) {
            Object host = value.asHostObject();
            if (host instanceof Collection<?> collection && holdsValues(collection)) {
                return copyElements(value, host instanceof Set<?> ? new LinkedHashSet<>() : new ArrayList<>(), ANY);
            }
            if (host instanceof Map<?, ?> map && holdsValues(map.values())) {
                return mapOf(ANY, ANY).convert(value);
            }
            return host;
        }
        if (value.hasArrayElements()) {
            // a Uint8Array says that it holds bytes where the Java type does not, a type variable for example
            return JsHostAccess.isBytes(value) ? JsHostAccess.toBytes(value) : copyElements(value, new ArrayList<>(), ANY);
        }
        if (value.hasHashEntries()) {
            return mapOf(ANY, ANY).convert(value);
        }
        if (JsEventLoop.isObject(value)) {
            if (value.hasIterator() && isSet(value)) {
                return copyElements(value, new LinkedHashSet<>(), ANY);
            }
            // what an async generator returns is a publisher where the declared type does not say so either
            Object publisher = JsEventLoop.publisher(value);
            if (publisher != null) {
                return publisher;
            }
            if (isPlain(value)) {
                return mapOf(ANY, ANY).convert(value);
            }
        }
        return value.as(Object.class);
    }

    /**
     * @param arguments The arguments of a call, as JavaScript gave them
     * @param index The place of an argument
     * @return The argument, or null where the call gave fewer
     */
    public static @Nullable Value at(Value[] arguments, int index) {
        return index < arguments.length ? arguments[index] : null;
    }

    /**
     * @param arguments The arguments of a call, as JavaScript gave them
     * @param index The place of the rest parameter of the method
     * @return The arguments that the rest parameter takes, as an array
     */
    public static Value rest(Value[] arguments, int index) {
        Object[] taken = index < arguments.length ? Arrays.copyOfRange(arguments, index, arguments.length, Object[].class) : new Object[0];
        return Value.asValue(ProxyArray.fromArray(taken));
    }

    // What a Java method that declares no type is handed a copy of: an array, a Map, and an object of no class.
    // An object of a class, a function, and a Java object passing through are handed over as they are.
    static boolean isCopiedUntyped(Value value) {
        if (value.isHostObject() || value.isProxyObject() || value.canExecute() || !value.hasMembers()) {
            return false;
        }
        return value.hasArrayElements() || value.hasHashEntries() || isPlain(value);
    }

    private static boolean isSet(Value value) {
        Value meta = value.getMetaObject();
        return meta != null && "Set".equals(meta.getMetaSimpleName());
    }

    // An object written as a literal or built up by assignment, and not an object of a class: its values are all it is
    private static boolean isPlain(Value value) {
        Value meta = value.getMetaObject();
        return meta == null || PLAIN_OBJECT.equals(meta.getMetaSimpleName());
    }

    /**
     * Gives JavaScript what stands for a Java object on a loop. To be called on the loop's thread.
     *
     * @param loop The loop
     * @param value A Java value
     * @return For an object of a data class a new JavaScript object of the class, for a constant of an enum of
     *     TypeScript the value of the member, and any other value as it is
     */
    public static @Nullable Object toJs(JsEventLoop loop, @Nullable Object value) {
        if (value instanceof JsEnum member) {
            return member.jsValue();
        }
        if (value instanceof JsError error) {
            // an error that was thrown on this loop is that error again
            Value thrown = error.micronautThrown(loop);
            if (thrown != null) {
                return thrown;
            }
        }
        if (value instanceof JsBeanHolder holder) {
            // the object of a bean on this loop, or the one object that Java was handed in its place
            return holder.micronautJsBean().on(loop);
        }
        if (value instanceof JsBlockingMethods viewed) {
            // a Java object that hands out data in turn: TypeScript is given a view of it that converts the data
            return loop.blockingView(viewed);
        }
        return value instanceof JsDataObject data ? loop.dataObject(data) : value;
    }

    /**
     * Gives JavaScript what a Java method returned, where the method is declared with Java's own types: data becomes
     * a JavaScript object, and a collection, a map or an optional that holds data becomes one of the same kind that
     * holds the JavaScript objects, so that TypeScript finds in it what the type arguments promise. Anything that
     * holds no data is handed on as it is. To be called on the loop's thread.
     *
     * @param loop The loop
     * @param value What Java returned
     * @return The value for JavaScript
     */
    public static @Nullable Object dataToJs(JsEventLoop loop, @Nullable Object value) {
        if (value instanceof JsViewedResult viewed) {
            return loop.view(viewed);
        }
        if (value instanceof JsError || isData(value)) {
            return toJs(loop, value);
        }
        if (value instanceof Optional<?> optional) {
            return optional.isPresent() && isData(optional.get()) ? Optional.ofNullable(toJs(loop, optional.get())) : value;
        }
        if (value instanceof Collection<?> collection && holdsData(collection)) {
            Collection<@Nullable Object> copy = value instanceof Set<?> ? new LinkedHashSet<>() : new ArrayList<>(collection.size());
            for (Object element : collection) {
                copy.add(toJs(loop, element));
            }
            return copy;
        }
        if (value instanceof Map<?, ?> map && holdsData(map.values())) {
            Map<Object, @Nullable Object> copy = new LinkedHashMap<>();
            map.forEach((key, element) -> copy.put(key, toJs(loop, element)));
            return copy;
        }
        return value;
    }

    /**
     * Gives JavaScript what Java returned for a method that a class of TypeScript declares. To be called on the loop's
     * thread.
     *
     * @param loop The loop
     * @param value What Java returned
     * @param plan How the result is copied where the class declares a collection of JavaScript, see
     *     {@link #copyToJs(JsEventLoop, Object, String)}, in {@code P} and parentheses where it declares a promise of one,
     *     or null where the result is handed over as {@link #dataToJs} does
     * @return What TypeScript declares
     */
    static @Nullable Object resultToJs(JsEventLoop loop, @Nullable Object value, @Nullable String plan) {
        if (value instanceof JsViewedResult viewed) {
            return plan != null && plan.startsWith("P(") && viewed.later() instanceof CompletionStage<?> stage
                ? loop.toPromise(stage, plan.substring(2, plan.length() - 1), viewed.viewed()) : loop.view(viewed);
        }
        if (plan == null || value == null) {
            return dataToJs(loop, value);
        }
        if (plan.startsWith("P(")) {
            return value instanceof CompletionStage<?> stage ? loop.toPromise(stage, plan.substring(2, plan.length() - 1)) : dataToJs(loop, value);
        }
        return copyToJs(loop, value, plan);
    }

    /**
     * @param value A value of JavaScript
     * @param type What Java takes
     * @return Whether it is a collection or a map of Java of that type that holds what stands for Java objects in
     *     JavaScript, and which Java is given a copy of that holds the Java objects
     */
    static boolean isHeldForJs(Value value, Class<?> type) {
        if (!value.isHostObject()) {
            return false;
        }
        Object host = value.asHostObject();
        return type.isInstance(host) && (host instanceof Collection<?> collection && holdsValues(collection)
            || host instanceof Map<?, ?> map && holdsValues(map.values()));
    }

    // Whether a collection of Java holds objects of JavaScript, as one does that TypeScript was handed with its data
    private static boolean holdsValues(Collection<?> held) {
        for (Object element : held) {
            if (element instanceof Value || element instanceof JsBlockingView) {
                return true;
            }
        }
        return false;
    }

    private static boolean isData(@Nullable Object value) {
        return value instanceof JsDataObject || value instanceof JsBeanHolder || value instanceof JsEnum || value instanceof JsBlockingMethods;
    }

    private static boolean holdsData(Collection<?> values) {
        for (Object value : values) {
            if (isData(value)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Copies a Java value and what it holds for JavaScript as the source declares it. Java has one map where
     * TypeScript tells a {@code Map} from an object that is used as one, so the build says which is meant. To be
     * called on the loop's thread.
     *
     * @param loop The loop
     * @param value A Java value
     * @param plan What the build knows of the declared type: {@code M} for a {@code Map} of JavaScript, {@code R}
     *     for an object used as a map, {@code L} for a list, {@code S} for a {@code Set} of JavaScript and {@code O} for a value
     *     that may be absent, each followed by the plan of what it holds in parentheses, and a dot for anything else
     * @return The copy
     */
    public static @Nullable Object copyToJs(JsEventLoop loop, @Nullable Object value, String plan) {
        return copyToJs(loop, value, PLANS.computeIfAbsent(plan, written -> CopyPlan.parse(written, new int[1])));
    }

    private static @Nullable Object copyToJs(JsEventLoop loop, @Nullable Object value, CopyPlan plan) {
        CopyPlan held = plan.held();
        if (held == null) {
            return plan.kind() == 'B' && value instanceof BigInteger number ? loop.newBigInt(number) : copyToJs(loop, value);
        }
        if (value instanceof Optional<?> optional) {
            // an optional stays one, as its type says, and holds what TypeScript gets for the value
            return plan.kind() == 'O' ? optional.map(present -> copyToJs(loop, present, held)) : copyToJs(loop, optional.orElse(null), plan);
        }
        if (value instanceof Map<?, ?> map && plan.kind() == 'M') {
            Value copy = loop.newMap();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.invokeMember("set", copyToJs(loop, entry.getKey()), copyToJs(loop, entry.getValue(), held));
            }
            return copy;
        }
        if (value instanceof Map<?, ?> map && plan.kind() == 'R') {
            Value object = loop.newObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                loop.define(object, memberName(entry.getKey()), copyToJs(loop, entry.getValue(), held));
            }
            return object;
        }
        if (value instanceof Collection<?> collection && plan.kind() == 'S') {
            Value copy = loop.newSet();
            for (Object element : collection) {
                copy.invokeMember("add", copyToJs(loop, element, held));
            }
            return copy;
        }
        if (value instanceof Collection<?> collection && plan.kind() == 'L') {
            Value array = loop.newArray();
            long index = 0;
            for (Object element : collection) {
                array.setArrayElement(index++, copyToJs(loop, element, held));
            }
            return array;
        }
        // not what the type declared: as the value itself says
        return copyToJs(loop, value);
    }

    // What is thrown where a schema refuses what a parameter marked @Checked was given: the module micronaut names
    // the method, and for each issue where it is and what the schema says of it
    static SchemaValidationException refused(Value method, Value paths, Value messages) {
        java.util.List<SchemaValidationException.Issue> issues = new java.util.ArrayList<>();
        for (long i = 0; i < messages.getArraySize(); i++) {
            issues.add(new SchemaValidationException.Issue(paths.getArrayElement(i).asString(), messages.getArrayElement(i).asString()));
        }
        return new SchemaValidationException(method.asString(), issues);
    }

    /**
     * Gives the constructor of a data class the argument of a parameter that has a default value in TypeScript.
     *
     * @param loop The loop
     * @param value What the Java object has for the property the parameter declares
     * @return The value, or {@code undefined} where Java has none: the constructor then uses its default
     */
    public static Object orDefault(JsEventLoop loop, @Nullable Object value) {
        return value == null ? loop.undefined() : value;
    }

    /**
     * Copies a Java value and what it holds for JavaScript. To be called on the loop's thread.
     *
     * @param loop The loop
     * @param value A Java value
     * @return An object of a data class as a new JavaScript object of the class, a collection as an array, a map as a
     *     plain object, or as a {@code Map} if it is the copy of one, and an optional as its value or {@code null},
     *     each with what it holds copied the same way; and any other value as it is
     */
    public static @Nullable Object copyToJs(JsEventLoop loop, @Nullable Object value) {
        if (value instanceof JsDataObject data) {
            return loop.dataObject(data);
        }
        if (value instanceof JsEnum member) {
            return member.jsValue();
        }
        if (value instanceof JsBeanHolder holder) {
            return holder.micronautJsBean().on(loop);
        }
        if (value instanceof JsBlockingMethods viewed) {
            return loop.blockingView(viewed);
        }
        if (value instanceof Optional<?> optional) {
            return optional.map(present -> copyToJs(loop, present));
        }
        if (value instanceof Collection<?> collection) {
            Value array = loop.newArray();
            long index = 0;
            for (Object element : collection) {
                array.setArrayElement(index++, copyToJs(loop, element));
            }
            return array;
        }
        if (value instanceof JsKeyedMap<?, ?> map) {
            // nothing declares what it is, and it was a Map of JavaScript when it was read
            Value copy = loop.newMap();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.invokeMember("set", copyToJs(loop, entry.getKey()), copyToJs(loop, entry.getValue()));
            }
            return copy;
        }
        if (value instanceof Map<?, ?> map) {
            Value object = loop.newObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                loop.define(object, memberName(entry.getKey()), copyToJs(loop, entry.getValue()));
            }
            return object;
        }
        return value;
    }

    // The name a key of a Java map has as the member of an object: that of a constant of an enum of TypeScript is
    // the value of the member
    private static String memberName(@Nullable Object key) {
        return String.valueOf(key instanceof JsEnum member ? member.jsValue() : key);
    }

    /**
     * How a value is copied for JavaScript.
     *
     * @param kind What it is: {@code M}, {@code R}, {@code L}, {@code O}, {@code B}, or a dot
     * @param held The plan of what it holds, or null where the value says all there is to know
     */
    private record CopyPlan(char kind, @Nullable CopyPlan held) {

        static CopyPlan parse(String plan, int[] position) {
            char kind = position[0] < plan.length() ? plan.charAt(position[0]++) : '.';
            if (kind == '.' || position[0] >= plan.length() || plan.charAt(position[0]) != '(') {
                return new CopyPlan(kind, null);
            }
            position[0]++;
            CopyPlan held = parse(plan, position);
            if (position[0] < plan.length() && plan.charAt(position[0]) == ')') {
                position[0]++;
            }
            return new CopyPlan(kind, held);
        }
    }
}
