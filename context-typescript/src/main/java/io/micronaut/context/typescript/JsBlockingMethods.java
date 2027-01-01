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
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionStage;

/**
 * A Java object and the methods of it that block. Given to a TypeScript class in place of the object, it shows those
 * methods as returning promises, and runs them off the event loop.
 *
 * <p>The build knows which methods are annotated {@link io.micronaut.core.annotation.Blocking}, so the type it
 * generates for a TypeScript class carries the calls. Nothing is looked up by reflection when the application runs.</p>
 *
 * @param target The Java object
 * @param methods The blocking methods by name
 * @param directMethods The methods that do not block and are given data or return it, by name
 * @param returning The names of the methods that return an object of the application which only the call names, as
 *     {@code getBean(Vehicle)} returns a bean
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public record JsBlockingMethods(Object target, Map<String, Method> methods, Map<String, Method> directMethods, Set<String> returning) {
    // The primitive types that a number of JavaScript is, from the narrowest to the widest
    private static final List<Class<?>> NUMBERS = List.of(int.class, long.class, float.class, double.class);

    /**
     * @param target The Java object
     * @param methods The blocking methods by name
     * @param directMethods The methods that do not block and are given data or return it, by name. They run on the
     *     event loop, with the arguments converted to the types the build knows and what they return converted back.
     * @param returning The names of the methods that return an object of the application which only the call
     *     names. The engine calls them as it calls any method, and TypeScript is given the object its loop has for
     *     the Java object that comes back.
     */
    public JsBlockingMethods {
        methods = Map.copyOf(methods);
        directMethods = Map.copyOf(directMethods);
        returning = Set.copyOf(returning);
    }

    /**
     * @param target The Java object
     * @param methods The blocking methods by name
     * @param directMethods The methods that do not block and are given data or return it, by name
     */
    public JsBlockingMethods(Object target, Map<String, Method> methods, Map<String, Method> directMethods) {
        this(target, methods, directMethods, Set.of());
    }

    /**
     * @param target The Java object
     * @param methods The blocking methods by name
     */
    public JsBlockingMethods(Object target, Map<String, Method> methods) {
        this(target, methods, Map.of());
    }

    /**
     * Starts the description of the blocking methods of a Java object, for the type the build generates.
     *
     * @param target The Java object
     * @param calls The generated type, which calls each method by its number
     * @return A builder to add the methods to
     */
    public static Builder of(Object target, JsBlockingCalls calls) {
        return new Builder(target, calls);
    }

    /**
     * Gives a TypeScript class an object of another whose methods a framework implements in Java, unless a class of
     * TypeScript implements them after all.
     *
     * @param view The view of the object
     * @return The view, or the object where it is a bean written in TypeScript, which JavaScript has its own object for
     */
    public static Object unlessBean(JsBlockingMethods view) {
        return view.target() instanceof JsBeanHolder bean ? bean : view;
    }

    /**
     * Describes a Java object that a method of a TypeScript class is called with, as one that the class is injected
     * with is. An object of a TypeScript class, data and what holds either are given as they are, since JavaScript has
     * objects of its own for them.
     *
     * @param calls The generated type of the class
     * @param view The number {@link JsBlockingCalls#blockingView} knows the declared type of the parameter by
     * @param argument The argument of the call
     * @return The object with its methods, or the argument as it is
     */
    public static @Nullable Object parameter(JsBlockingCalls calls, int view, @Nullable Object argument) {
        return argument == null || argument instanceof JsBeanHolder || argument instanceof JsDataObject || argument instanceof JsBlockingMethods
            || argument instanceof Value || argument instanceof Collection<?> || argument instanceof Map<?, ?> || argument instanceof Optional<?>
            ? argument : calls.blockingView(view, argument);
    }

    /**
     * Starts the description of a Java object that has no method the generated type calls by a number: only methods
     * the engine calls, of which TypeScript is given the object of its loop for a bean that comes back.
     *
     * @param target The Java object
     * @return A builder to name the methods
     */
    public static Builder of(Object target) {
        return new Builder(target, (method, object, arguments) -> {
            throw new IllegalArgumentException("Not a method the generated type calls: " + method);
        });
    }

    /**
     * Converts an argument of a blocking method on the loop's thread, and refuses one that would still be a
     * JavaScript object afterwards: the method runs on another thread, which may not read it while the loop runs. A
     * function for a functional interface runs on the loop as the method calls it, while the method waits.
     *
     * @param argument The argument JavaScript gave
     * @param type The type the Java method declares
     * @param <T> The type
     * @return The Java value, null for null and undefined
     */
    // Value.as gives null for null and undefined, which the inspections take for a method that never does
    @SuppressWarnings({"ConstantValue", "DataFlowIssue"})
    public static <T> @Nullable T argument(Value argument, Class<T> type) {
        return argument(argument, JsFunctions.converted(argument, type, true).value(), type);
    }

    private static <T> @Nullable T argument(Value argument, @Nullable T converted, Class<?> type) {
        if (converted == null || converted instanceof String || converted instanceof Number || converted instanceof Boolean || converted instanceof Character) {
            return converted;
        }
        Value guest = Value.asValue(converted);
        if (guest.isHostObject() || guest.isString() || guest.isNumber() || guest.isBoolean()) {
            return converted;
        }
        throw new IllegalArgumentException("A blocking method is given Java objects and values copied out of JavaScript, or a function where it declares a functional interface: ["
            + argument + "] cannot be passed as [" + type.getName() + "]");
    }

    // Whether a method that takes some types is to be chosen before one that takes others, for the same arguments
    private static boolean isMoreSpecific(List<Class<?>> types, List<Class<?>> others) {
        if (types.size() != others.size() || types.equals(others)) {
            return false;
        }
        for (int i = 0; i < types.size(); i++) {
            Class<?> type = types.get(i);
            Class<?> otherType = others.get(i);
            // a primitive type has no supertype: Java gives it to an Object where nothing else takes it, and a number to a
            // wider type
            boolean widens = type.isPrimitive() && otherType == Object.class || NUMBERS.contains(type) && NUMBERS.indexOf(type) < NUMBERS.indexOf(otherType);
            if (!otherType.isAssignableFrom(type) && !widens) {
                return false;
            }
        }
        return true;
    }

    // A copy of what holds Java objects with the description of the view of each in its place. What is neither a
    // collection, a map, an optional nor a publisher, an iterable of its own for example, is handed over as it is.
    static Object viewedItems(JsBlockingCalls calls, int view, Object result) {
        if (result instanceof Optional<?> optional) {
            return optional.map(item -> calls.blockingView(view, item));
        }
        if (result instanceof Map<?, ?> map) {
            Map<@Nullable Object, @Nullable Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(key, item == null ? null : calls.blockingView(view, item)));
            return copy;
        }
        if (result instanceof Collection<?> collection) {
            Collection<@Nullable Object> copy = result instanceof Set<?> ? new LinkedHashSet<>() : new ArrayList<>(collection.size());
            for (Object item : collection) {
                copy.add(item == null ? null : calls.blockingView(view, item));
            }
            return copy;
        }
        return result;
    }

    // The description of the view of what a method returned: of the object itself or of what it holds. What a
    // stage or a publisher gives is viewed as it arrives.
    static Object viewedResult(JsBlockingCalls calls, int view, boolean items, Object result) {
        if (result instanceof CompletionStage<?> || JsEventLoop.isPublisher(result)) {
            return new JsViewedResult(result, item -> viewedResult(calls, view, items, item));
        }
        return items ? viewedItems(calls, view, result) : calls.blockingView(view, result);
    }

    /**
     * Collects the blocking methods of a Java object. Overloads of a name are tried in the order they were added, but
     * for one that takes subtypes of what another takes, which is tried before it as Java chooses it: the first that takes as many arguments as were given, and whose types the arguments are, or convert to where they are
     * no Java objects, is called. One that takes a function by an interface with another number of parameters, or a Java
     * object as an interface it does not implement, is called where no other takes the arguments.
     * The blocking methods of a name are tried before those that do not block.
     */
    public static final class Builder {
        // The number of a method that the generated type does not call
        private static final int ELSEWHERE = -1;

        private final Object target;
        private final JsBlockingCalls calls;
        private final Map<String, List<Overload>> overloads = new LinkedHashMap<>();
        private final Map<String, List<Overload>> direct = new LinkedHashMap<>();
        private final Set<String> returning = new LinkedHashSet<>();
        private final Map<Integer, String> plans = new LinkedHashMap<>();
        private final Map<Integer, Map<Integer, PolyglotValueConverter<?>>> converters = new LinkedHashMap<>();

        private Builder(Object target, JsBlockingCalls calls) {
            this.target = target;
            this.calls = calls;
        }

        /**
         * @param name The name of the method
         * @param number The number {@link JsBlockingCalls#blockingCall} knows the method by
         * @param parameterTypes The types the method declares for its parameters
         * @return This builder
         */
        public Builder method(String name, int number, Class<?>... parameterTypes) {
            add(overloads.computeIfAbsent(name, ignored -> new ArrayList<>()), new Overload(number, List.of(parameterTypes)));
            return this;
        }

        /**
         * Adds a method that does not block and is given data or returns it, or has the name of one that blocks.
         *
         * @param name The name of the method
         * @param number The number {@link JsBlockingCalls#blockingCall} knows the method by
         * @param parameterTypes The types of the parameters, with the type arguments the object is declared with
         * @return This builder
         */
        public Builder direct(String name, int number, Class<?>... parameterTypes) {
            add(direct.computeIfAbsent(name, ignored -> new ArrayList<>()), new Overload(number, List.of(parameterTypes)));
            return this;
        }

        // Adds an overload before the first that takes supertypes of what it takes, which an argument for it fits as well
        private static void add(List<Overload> candidates, Overload added) {
            int place = 0;
            while (place < candidates.size() && !added.isMoreSpecificThan(candidates.get(place))) {
                place++;
            }
            candidates.add(place, added);
        }

        /**
         * Names a method that returns an object of the application which only the call names: a bean by its
         * class, as {@code getBean(Vehicle)}. Java has the Java object of such a bean. TypeScript is given the
         * object its event loop has.
         *
         * @param name The name of the method, for all its overloads
         * @return This builder
         */
        public Builder returning(String name) {
            returning.add(name);
            return this;
        }

        /**
         * Says that what a method returns is a Java object which hands out data in turn, so that TypeScript is
         * given a view of it and not the object itself.
         *
         * @param number The number of the method
         * @param view The number {@link JsBlockingCalls#blockingView} knows the returned type by
         * @return This builder
         */
        public Builder viewed(int number, int view) {
            for (Map<String, List<Overload>> named : List.of(overloads, direct)) {
                for (List<Overload> candidates : named.values()) {
                    candidates.replaceAll(candidate -> candidate.number == number ? new Overload(number, candidate.parameterTypes, view, false, candidate.single, candidate.later, candidate.varargs) : candidate);
                }
            }
            return this;
        }

        /**
         * Says that a method is declared in TypeScript to return a collection of JavaScript, so that TypeScript is
         * given a copy of that kind.
         *
         * @param number The number of the method
         * @param plan How the result is copied, see {@link JsConversions#resultToJs}
         * @return This builder
         */
        public Builder declared(int number, String plan) {
            plans.put(number, plan);
            return this;
        }

        /**
         * Says how a parameter of a method is converted whose class does not tell what it holds, as a list of
         * constants of an enum.
         *
         * @param number The number of the method
         * @param parameter The place of the parameter
         * @param converter Converts the argument
         * @return This builder
         */
        public Builder given(int number, int parameter, PolyglotValueConverter<?> converter) {
            converters.computeIfAbsent(number, ignored -> new LinkedHashMap<>()).put(parameter, converter);
            return this;
        }

        /**
         * Says that what a method returns is a list, a set, a map or an optional of Java objects which hand out data in
         * turn, so that TypeScript is given a view of each and not the objects themselves.
         *
         * @param number The number of the method
         * @param view The number {@link JsBlockingCalls#blockingView} knows the type of what is held by
         * @return This builder
         */
        public Builder viewedItems(int number, int view) {
            for (Map<String, List<Overload>> named : List.of(overloads, direct)) {
                for (List<Overload> candidates : named.values()) {
                    candidates.replaceAll(candidate -> candidate.number == number ? new Overload(number, candidate.parameterTypes, view, true, candidate.single, candidate.later, candidate.varargs) : candidate);
                }
            }
            return this;
        }

        /**
         * Says that a parameter of a method is a function whose result arrives later, as a supplier of a stage is: the
         * method is given the stage, and does not wait for what the function returns.
         *
         * @param number The number of the method
         * @param parameter The place of the parameter
         * @return This builder
         */
        public Builder later(int number, int parameter) {
            for (List<Overload> candidates : overloads.values()) {
                candidates.replaceAll(candidate -> {
                    if (candidate.number != number) {
                        return candidate;
                    }
                    Set<Integer> later = new LinkedHashSet<>(candidate.later);
                    later.add(parameter);
                    return new Overload(number, candidate.parameterTypes, candidate.view, candidate.items, candidate.single, later, candidate.varargs);
                });
            }
            return this;
        }

        /**
         * Says that what a method returns is a publisher of one item at most, whatever its type: the method is
         * marked {@link io.micronaut.core.async.annotation.SingleResult}. TypeScript awaits what it returns.
         *
         * @param number The number of the method
         * @return This builder
         */
        public Builder single(int number) {
            for (Map<String, List<Overload>> named : List.of(overloads, direct)) {
                for (List<Overload> candidates : named.values()) {
                    candidates.replaceAll(candidate -> candidate.number == number ? new Overload(number, candidate.parameterTypes, candidate.view, candidate.items, true, candidate.later, candidate.varargs) : candidate);
                }
            }
            return this;
        }

        /**
         * Says that a method takes varargs: TypeScript gives what they take one by one, and the method has them as an array.
         *
         * @param number The number of the method
         * @return This builder
         */
        public Builder varargs(int number) {
            for (Map<String, List<Overload>> named : List.of(overloads, direct)) {
                for (List<Overload> candidates : named.values()) {
                    candidates.replaceAll(candidate -> candidate.number == number ? new Overload(number, candidate.parameterTypes, candidate.view, candidate.items, candidate.single, candidate.later, true) : candidate);
                }
            }
            return this;
        }

        /**
         * Adds a method that the generated type does not call, of the name of one that does not block and takes varargs. A
         * call that Java would make of this method, and not of the one with varargs, is left to the engine.
         *
         * @param name The name of the method
         * @param varargs Whether it takes varargs itself
         * @param parameterTypes The types the method declares for its parameters
         * @return This builder
         */
        public Builder elsewhere(String name, boolean varargs, Class<?>... parameterTypes) {
            direct.computeIfAbsent(name, ignored -> new ArrayList<>()).add(new Overload(ELSEWHERE, List.of(parameterTypes), -1, false, false, Set.of(), varargs));
            return this;
        }

        /**
         * @return The Java object with its blocking methods
         */
        public JsBlockingMethods build() {
            Map<String, Method> methods = new LinkedHashMap<>();
            overloads.forEach((name, candidates) -> methods.put(name, arguments -> prepare(name, List.copyOf(candidates), arguments, true)));
            Map<String, Method> directMethods = new LinkedHashMap<>();
            direct.forEach((name, candidates) -> directMethods.put(name, arguments -> prepare(name, List.copyOf(candidates), arguments, false)));
            return new JsBlockingMethods(target, methods, directMethods, returning);
        }

        private Prepared prepare(String name, List<Overload> declared, Value[] arguments, boolean leavesLoop) {
            RuntimeException refused = null;
            Set<Overload> candidates = candidates(declared, arguments);
            Prepared misfit = null;
            for (Overload candidate : candidates) {
                List<Class<?>> types = candidate.typesOf(arguments.length);
                if (types == null) {
                    continue;
                }
                try {
                    @Nullable Object[] converted = new Object[arguments.length];
                    boolean fits = true;
                    for (int i = 0; i < converted.length; i++) {
                        // what stays on the loop may be anything GraalJS converts, a view of a JavaScript object included
                        Class<?> type = types.get(i);
                        @Nullable Object viewed = arguments[i].isProxyObject() && arguments[i].asProxyObject() instanceof JsBlockingView view ? view.target() : null;
                        if (type.isInstance(viewed)) {
                            // a view of a Java object goes back to Java as the object
                            converted[i] = viewed;
                        } else {
                            PolyglotValueConverter<?> converter = converters.getOrDefault(candidate.number, Map.of()).get(i);
                            JsFunctions.Converted<?> argument = converter != null && isCopiedOnce(arguments[i], type) ? new JsFunctions.Converted<>(converter.convert(arguments[i]), true)
                                : JsFunctions.converted(arguments[i], type, leavesLoop && !candidate.isLater(i));
                            converted[i] = leavesLoop ? argument(arguments[i], argument.value(), type) : argument.value();
                            fits &= argument.fits() && isFitting(arguments[i], viewed, type);
                        }
                    }
                    if (candidate.number == ELSEWHERE) {
                        if (fits) {
                            // no method is prepared, which leaves the call to the engine
                            misfit = null;
                            break;
                        }
                        continue;
                    }
                    Callable<?> call = call(candidate, candidate.declared(converted));
                    if (fits) {
                        return new Prepared(call, true, candidate.ranked(arguments.length));
                    }
                    if (misfit == null) {
                        misfit = new Prepared(call, false, candidate.ranked(arguments.length));
                    }
                } catch (ClassCastException | IllegalArgumentException | NullPointerException e) {
                    refused = refused == null ? e : refused;
                }
            }
            if (misfit != null) {
                return misfit;
            }
            throw new IllegalArgumentException("No method [" + name + "] of [" + target.getClass().getName() + "] takes the "
                + arguments.length + " argument(s) given" + (refused == null ? "" : ": " + refused.getMessage()), refused);
        }

        // The methods in the order they are tried. As Java does, one that takes the arguments as they are goes before one with
        // varargs. Among each of these, a class of JavaScript is a class to Java before it is anything else: the engine would
        // also hand it over as an object of any interface, an Argument for example, which it is not.
        private static Set<Overload> candidates(List<Overload> declared, Value[] arguments) {
            List<Overload> fixed = new ArrayList<>(declared.stream().filter(candidate -> !candidate.varargs && candidate.number != ELSEWHERE).toList());
            declared.stream().filter(candidate -> !candidate.varargs && candidate.number == ELSEWHERE).forEach(fixed::add);
            List<Overload> varargs = varargs(declared, arguments.length);
            Set<Overload> candidates = new LinkedHashSet<>();
            fixed.stream().filter(candidate -> takesClasses(candidate, arguments, false)).forEach(candidates::add);
            fixed.stream().filter(candidate -> takesClasses(candidate, arguments, true)).forEach(candidates::add);
            varargs.stream().filter(candidate -> takesClasses(candidate, arguments, false)).forEach(candidates::add);
            candidates.addAll(fixed);
            candidates.addAll(varargs);
            return candidates;
        }

        // The methods with varargs that take as many arguments, the one with the more specific types for them first
        private static List<Overload> varargs(List<Overload> declared, int arguments) {
            List<Overload> ordered = new ArrayList<>();
            for (Overload candidate : declared) {
                if (!candidate.varargs || candidate.typesOf(arguments) == null) {
                    continue;
                }
                List<Class<?>> types = candidate.ranked(arguments);
                int place = 0;
                while (place < ordered.size() && !isMoreSpecific(types, ordered.get(place).ranked(arguments))) {
                    place++;
                }
                ordered.add(place, candidate);
            }
            return ordered;
        }

        private Callable<?> call(Overload overload, @Nullable Object[] arguments) {
            int number = overload.number;
            int view = overload.view;
            boolean items = overload.items;
            boolean single = overload.single;
            String plan = plans.get(number);
            // a list that may hold null
            List<@Nullable Object> given = Collections.unmodifiableList(Arrays.asList(arguments));
            return () -> {
                Object result = calls.blockingCall(number, target, given);
                if (single && result instanceof Publisher<?> publisher) {
                    result = new JsSinglePublisher<>(publisher);
                }
                // the description of a view is all Java: the loop makes the view of it as it hands it over
                if (result == null || view < 0) {
                    return result == null || plan == null ? result : new Declared(result, plan);
                }
                return viewedResult(calls, view, items, result);
            };
        }

        // Whether an argument is a collection of JavaScript that a parameter takes a copy of. It is read once: a generator gives
        // what it has a single time. A Java object is given as it is.
        private static boolean isCopiedOnce(Value argument, Class<?> type) {
            return Iterable.class.isAssignableFrom(type) ? JsHostAccess.isIterated(argument)
                : Map.class.isAssignableFrom(type) && JsHostAccess.isMapped(argument);
        }

        // Whether an argument is what the parameter declares, and not only something the engine makes that of: it makes any
        // interface of a Java object that does not implement it
        private static boolean isFitting(Value argument, @Nullable Object viewed, Class<?> type) {
            if (viewed != null) {
                return false;
            }
            return !argument.isHostObject() || type.isInstance(argument.asHostObject());
        }

        // Whether a method is given a class, and declares one wherever it is, or also a type that a Java class has
        private static boolean takesClasses(Overload candidate, Value[] arguments, boolean orSupertype) {
            List<Class<?>> types = candidate.typesOf(arguments.length);
            if (types == null) {
                return false;
            }
            boolean any = false;
            for (int i = 0; i < arguments.length; i++) {
                Value argument = arguments[i];
                // a class of JavaScript, or a Java type that TypeScript imported
                boolean isJavaClass = argument.isHostObject() && argument.asHostObject() instanceof Class<?>;
                if (isJavaClass || !argument.isHostObject() && argument.canInstantiate() && argument.hasMember("prototype")) {
                    if (types.get(i) != Class.class && !(orSupertype && isJavaClass && types.get(i).isAssignableFrom(Class.class))) {
                        return false;
                    }
                    any = true;
                }
            }
            return any;
        }

        private record Overload(int number, List<Class<?>> parameterTypes, int view, boolean items, boolean single, Set<Integer> later,
                                boolean varargs) {

            Overload(int number, List<Class<?>> parameterTypes) {
                this(number, parameterTypes, -1, false, false, Set.of(), false);
            }

            // The type of each argument of a call, or null where the method does not take as many: varargs take any number
            @Nullable List<Class<?>> typesOf(int arguments) {
                if (!varargs) {
                    return parameterTypes.size() == arguments ? parameterTypes : null;
                }
                int fixed = parameterTypes.size() - 1;
                if (arguments < fixed) {
                    return null;
                }
                List<Class<?>> types = new ArrayList<>(parameterTypes.subList(0, fixed));
                types.addAll(Collections.nCopies(arguments - fixed, parameterTypes.get(fixed).getComponentType()));
                return types;
            }

            // Whether an argument is a function that returns a stage: the varargs are declared by one parameter
            boolean isLater(int argument) {
                return later.contains(varargs ? Math.min(argument, parameterTypes.size() - 1) : argument);
            }

            // The arguments of a call as the method declares them: the last is an array of what the varargs take
            @Nullable Object[] declared(@Nullable Object[] converted) {
                if (!varargs) {
                    return converted;
                }
                int fixed = parameterTypes.size() - 1;
                @Nullable Object[] declared = Arrays.copyOf(converted, fixed + 1);
                @Nullable Object[] taken = Arrays.copyOfRange(converted, fixed, converted.length);
                Class<?> type = parameterTypes.get(fixed);
                declared[fixed] = type.getComponentType().isPrimitive() ? Value.asValue(ProxyArray.fromArray(taken)).as(type)
                    : Arrays.copyOf(taken, taken.length, type.asSubclass(Object[].class));
                return declared;
            }

            boolean isMoreSpecificThan(Overload other) {
                return isMoreSpecific(parameterTypes, other.parameterTypes);
            }

            // The types that tell which of two methods with varargs is the more specific, none for one without
            List<Class<?>> ranked(int arguments) {
                return varargs ? Objects.requireNonNull(typesOf(arguments + 1)) : List.of();
            }
        }
    }

    /**
     * What a method returned that is declared in TypeScript to return a collection of JavaScript.
     *
     * @param value What it returned
     * @param plan How it is copied
     */
    record Declared(Object value, String plan) {
    }

    /**
     * One blocking method.
     */
    @FunctionalInterface
    public interface Method {

        /**
         * Reads the arguments on the loop's thread.
         *
         * @param arguments The arguments JavaScript gave
         * @return The call of the Java method, which runs on a thread that may block
         */
        Prepared prepare(Value[] arguments);
    }

    /**
     * A call of a Java method with its arguments.
     *
     * @param call The call
     * @param fits Whether the arguments are what the method declares, and not only something the engine makes that of
     * @param varargs Where the method takes them as varargs, the types it takes: of each argument, and of one more, which
     *     tells what the varargs are where the call gives none
     */
    public record Prepared(Callable<?> call, boolean fits, List<Class<?>> varargs) {

        /**
         * @param call The call
         * @param fits Whether the arguments are what the method declares, and not only something the engine makes that of
         */
        public Prepared(Callable<?> call, boolean fits) {
            this(call, fits, List.of());
        }

        // Whether Java chooses this method, where the arguments fit both: one that takes them as they are goes before
        // one with varargs, and of those the one with the more specific types
        boolean goesBefore(Prepared other) {
            return varargs.isEmpty() ? !other.varargs.isEmpty() : !other.varargs.isEmpty() && isMoreSpecific(varargs, other.varargs);
        }
    }
}
