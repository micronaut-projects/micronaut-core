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
        private final Object target;
        private final JsBlockingCalls calls;
        private final Map<String, List<Overload>> overloads = new LinkedHashMap<>();
        private final Map<String, List<Overload>> direct = new LinkedHashMap<>();
        private final Set<String> returning = new LinkedHashSet<>();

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
                    candidates.replaceAll(candidate -> candidate.number == number ? new Overload(number, candidate.parameterTypes, view, false, candidate.single, candidate.later) : candidate);
                }
            }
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
                    candidates.replaceAll(candidate -> candidate.number == number ? new Overload(number, candidate.parameterTypes, view, true, candidate.single, candidate.later) : candidate);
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
                    return new Overload(number, candidate.parameterTypes, candidate.view, candidate.items, candidate.single, later);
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
                    candidates.replaceAll(candidate -> candidate.number == number ? new Overload(number, candidate.parameterTypes, candidate.view, candidate.items, true, candidate.later) : candidate);
                }
            }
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
            // A class of JavaScript is a class to Java before it is anything else: the engine would also hand it
            // over as an object of any interface, an Argument for example, which it is not
            List<Overload> candidates = new ArrayList<>(declared.size());
            for (Overload candidate : declared) {
                if (takesClasses(candidate, arguments)) {
                    candidates.add(candidate);
                }
            }
            for (Overload candidate : declared) {
                if (!candidates.contains(candidate)) {
                    candidates.add(candidate);
                }
            }
            Callable<?> misfit = null;
            for (Overload candidate : candidates) {
                if (candidate.parameterTypes.size() != arguments.length) {
                    continue;
                }
                try {
                    @Nullable Object[] converted = new Object[arguments.length];
                    boolean fits = true;
                    for (int i = 0; i < converted.length; i++) {
                        // what stays on the loop may be anything GraalJS converts, a view of a JavaScript object included
                        Class<?> type = candidate.parameterTypes.get(i);
                        @Nullable Object viewed = arguments[i].isProxyObject() && arguments[i].asProxyObject() instanceof JsBlockingView view ? view.target() : null;
                        if (type.isInstance(viewed)) {
                            // a view of a Java object goes back to Java as the object
                            converted[i] = viewed;
                        } else {
                            JsFunctions.Converted<?> argument = JsFunctions.converted(arguments[i], type, leavesLoop && !candidate.later.contains(i));
                            converted[i] = leavesLoop ? argument(arguments[i], argument.value(), type) : argument.value();
                            fits &= argument.fits() && isFitting(arguments[i], viewed, type);
                        }
                    }
                    Callable<?> call = call(candidate, converted);
                    if (fits) {
                        return new Prepared(call, true);
                    }
                    misfit = misfit == null ? call : misfit;
                } catch (ClassCastException | IllegalArgumentException | NullPointerException e) {
                    refused = refused == null ? e : refused;
                }
            }
            if (misfit != null) {
                return new Prepared(misfit, false);
            }
            throw new IllegalArgumentException("No method [" + name + "] of [" + target.getClass().getName() + "] takes the "
                + arguments.length + " argument(s) given" + (refused == null ? "" : ": " + refused.getMessage()), refused);
        }

        private Callable<?> call(Overload overload, @Nullable Object[] arguments) {
            int number = overload.number;
            int view = overload.view;
            boolean items = overload.items;
            boolean single = overload.single;
            // a list that may hold null
            List<@Nullable Object> given = Collections.unmodifiableList(Arrays.asList(arguments));
            return () -> {
                Object result = calls.blockingCall(number, target, given);
                if (single && result instanceof Publisher<?> publisher) {
                    result = new JsSinglePublisher<>(publisher);
                }
                // the description of a view is all Java: the loop makes the view of it as it hands it over
                return result == null || view < 0 ? result : viewedResult(calls, view, items, result);
            };
        }

        // Whether an argument is what the parameter declares, and not only something the engine makes that of: it makes any
        // interface of a Java object that does not implement it
        private static boolean isFitting(Value argument, @Nullable Object viewed, Class<?> type) {
            if (viewed != null) {
                return false;
            }
            return !argument.isHostObject() || type.isInstance(argument.asHostObject());
        }

        // Whether a method declares a class wherever it is given a class of JavaScript, and is given one
        private static boolean takesClasses(Overload candidate, Value[] arguments) {
            boolean any = false;
            for (int i = 0; i < arguments.length && i < candidate.parameterTypes.size(); i++) {
                Value argument = arguments[i];
                // a class of JavaScript, or a Java type that TypeScript imported
                boolean isClass = argument.isHostObject() ? argument.asHostObject() instanceof Class<?>
                    : argument.canInstantiate() && argument.hasMember("prototype");
                if (isClass) {
                    if (candidate.parameterTypes.get(i) != Class.class) {
                        return false;
                    }
                    any = true;
                }
            }
            return any && candidate.parameterTypes.size() == arguments.length;
        }

        private record Overload(int number, List<Class<?>> parameterTypes, int view, boolean items, boolean single, Set<Integer> later) {

            Overload(int number, List<Class<?>> parameterTypes) {
                this(number, parameterTypes, -1, false, false, Set.of());
            }

            boolean isMoreSpecificThan(Overload other) {
                if (parameterTypes.size() != other.parameterTypes.size() || parameterTypes.equals(other.parameterTypes)) {
                    return false;
                }
                for (int i = 0; i < parameterTypes.size(); i++) {
                    Class<?> type = parameterTypes.get(i);
                    Class<?> otherType = other.parameterTypes.get(i);
                    // a primitive type has no supertype, and Java gives it to an Object where nothing else takes it
                    if (!otherType.isAssignableFrom(type) && !(type.isPrimitive() && otherType == Object.class)) {
                        return false;
                    }
                }
                return true;
            }
        }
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
     */
    public record Prepared(Callable<?> call, boolean fits) {
    }
}
