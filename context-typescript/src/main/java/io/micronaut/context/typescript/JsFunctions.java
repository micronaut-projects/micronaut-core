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

import io.micronaut.core.annotation.Internal;

import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Hands a function of JavaScript to Java as a functional interface. GraalJS does that by itself, and what it hands
 * over calls the function on whichever thread Java calls it from. A function belongs to the context of one event
 * loop, which only one thread may be in at a time: a route handler that another loop calls would run into the
 * loop that created it. So Java is handed an object that carries each call to the loop of the function, as the calls
 * of an object of a TypeScript class are carried to the loop of the object. The build writes what makes the object of
 * each interface, see {@link JsFunctionTypes}.
 *
 * <p>A call made on that loop runs there and then. One made by another thread is run by the loop: the caller waits
 * where the interface gives the result at once, and is handed a stage or a publisher where it declares one.</p>
 */
@Internal
final class JsFunctions {

    // the functional interfaces of the JDK that the declarations write as functions
    private static final JsFunctionTypes STANDARD = new JsFunctionTypes() {
        @Override
        public void list(Listed to) {
            to.add(Function.class, 1, Object.class);
            to.add(BiFunction.class, 2, Object.class);
            to.add(UnaryOperator.class, 1, Object.class);
            to.add(BinaryOperator.class, 2, Object.class);
            to.add(Supplier.class, 0, Object.class);
            to.add(Callable.class, 0, Object.class);
            to.add(Consumer.class, 1, void.class);
            to.add(BiConsumer.class, 2, void.class);
            to.add(Runnable.class, 0, void.class);
            to.add(Predicate.class, 1, boolean.class);
            to.add(BiPredicate.class, 2, boolean.class);
            to.add(Comparator.class, 2, int.class);
        }

        @Override
        public @Nullable Object function(String type, Call call) {
            return switch (type) {
                case "java.util.function.Function" -> (Function<Object, @Nullable Object>) given -> call.call(new Object[] {given});
                case "java.util.function.BiFunction" -> (BiFunction<Object, Object, @Nullable Object>) (one, other) -> call.call(new Object[] {one, other});
                case "java.util.function.UnaryOperator" -> (UnaryOperator<@Nullable Object>) given -> call.call(new @Nullable Object[] {given});
                case "java.util.function.BinaryOperator" -> (BinaryOperator<@Nullable Object>) (one, other) -> call.call(new @Nullable Object[] {one, other});
                case "java.util.function.Supplier" -> (Supplier<@Nullable Object>) () -> call.call(new Object[0]);
                case "java.util.concurrent.Callable" -> (Callable<@Nullable Object>) () -> call.call(new Object[0]);
                case "java.util.function.Consumer" -> (Consumer<Object>) given -> call.call(new Object[] {given});
                case "java.util.function.BiConsumer" -> (BiConsumer<Object, Object>) (one, other) -> call.call(new Object[] {one, other});
                case "java.lang.Runnable" -> (Runnable) () -> call.call(new Object[0]);
                case "java.util.function.Predicate" -> (Predicate<Object>) given -> Boolean.TRUE.equals(call.call(new Object[] {given}));
                case "java.util.function.BiPredicate" -> (BiPredicate<Object, Object>) (one, other) -> Boolean.TRUE.equals(call.call(new Object[] {one, other}));
                case "java.util.Comparator" -> (Comparator<Object>) (one, other) -> Objects.requireNonNull(call.<Integer>call(new Object[] {one, other}));
                default -> null;
            };
        }
    };

    private JsFunctions() {
    }

    /**
     * Has a function converted to each functional interface as an object that calls it on its loop.
     *
     * @param builder The host access being built
     * @param listed The interfaces the build found, beside those of the JDK
     * @param isType Whether a function is a type to Java, a class or an annotation, which no interface is given
     */
    static void register(HostAccess.Builder builder, Collection<? extends JsFunctionTypes> listed, Predicate<Value> isType) {
        Map<Class<?>, Listed> types = new LinkedHashMap<>();
        STANDARD.list((type, parameters, returns) -> types.putIfAbsent(type, new Listed(STANDARD, parameters, returns)));
        Set<Class<?>> viewed = new LinkedHashSet<>();
        viewed.add(Object.class);
        for (JsFunctionTypes found : listed) {
            found.list(new JsFunctionTypes.Listed() {
                @Override
                public void add(Class<?> type, int parameters, Class<?> returns) {
                    types.putIfAbsent(type, new Listed(found, parameters, returns));
                }

                @Override
                public void view(Class<?> type) {
                    viewed.add(type);
                }
            });
        }
        // a class of TypeScript is a function to JavaScript, and one that cannot be called: where Java has an overload
        // that takes a class and one that takes a function, bean(Class) and bean(Supplier), it goes to the first
        Predicate<Value> isGiven = value -> isFunction(value) && !isType.test(value);
        types.forEach((type, known) -> register(builder, type, known, isGiven));
        viewed.forEach(type -> unwrap(builder, type));
    }

    // A view of a Java object that TypeScript hands to a Java method is the object again. The engine would hand
    // over the view, or an object it makes of the declared interface that calls the view.
    private static <T> void unwrap(HostAccess.Builder builder, Class<T> type) {
        builder.targetTypeMapping(Value.class, type, value -> viewed(value, type) != null, value -> type.cast(viewed(value, type)),
            HostAccess.TargetMappingPrecedence.HIGHEST);
    }

    private static @Nullable Object viewed(Value value, Class<?> type) {
        return value.isProxyObject() && value.asProxyObject() instanceof JsBlockingView view && type.isInstance(view.target()) ? view.target() : null;
    }

    // Every mapping is applied before the conversion of the engine, which would call the function on any thread.
    // Their precedence decides which of two overloads that take a function is given it. The engine by itself
    // prefers java.util.function.Function to another functional interface and reports an error between any other
    // two, and the declarations of the Java types count on the first: Function keeps that place. Between two
    // others, the function goes to the interface whose method takes as many parameters as the function declares,
    // as a lambda of Java does: before(request => ...) and before((request, context) => ...) reach different
    // overloads. A function that declares fewer parameters than either is still an error between the two.
    private static <T> void register(HostAccess.Builder builder, Class<T> type, Listed known, Predicate<Value> isGiven) {
        if (type == Function.class) {
            builder.targetTypeMapping(Value.class, type, isGiven, function -> bound(function, type, known, true),
                HostAccess.TargetMappingPrecedence.HIGHEST);
            return;
        }
        builder.targetTypeMapping(Value.class, type, value -> isGiven.test(value) && declared(value) == known.parameters(),
            function -> bound(function, type, known, true), HostAccess.TargetMappingPrecedence.HIGH);
        builder.targetTypeMapping(Value.class, type, value -> isGiven.test(value) && declared(value) != known.parameters(),
            function -> bound(function, type, known, false), HostAccess.TargetMappingPrecedence.LOW);
    }

    /**
     * Converts an argument of a Java method, and tells whether a function was handed over as an interface whose method
     * takes another number of parameters than the function declares: an overload that takes a fitting one goes before it.
     *
     * @param argument The argument
     * @param type The type of the parameter
     * @param awaited Whether the method blocks. Where a function returns a promise, the thread that calls it then waits
     *     for the value: what the method does around the call, as a transaction it ends, comes after all the function does.
     * @param <T> The type of the parameter
     * @return What the method is given
     */
    static <T> Converted<T> converted(Value argument, Class<T> type, boolean awaited) {
        // the loop this runs on, which is closed with its group
        //noinspection resource
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            return new Converted<>(argument.as(type), true);
        }
        Handover before = loop.handover();
        Handover handover = new Handover(awaited);
        loop.handover(handover);
        try {
            T converted = argument.as(type);
            return new Converted<>(converted, handover.fits);
        } finally {
            loop.handover(before);
        }
    }

    private static boolean isFunction(@Nullable Value value) {
        return value != null && value.canExecute() && !value.isHostObject() && !value.isProxyObject();
    }

    // The number of parameters a function declares, before the first that has a default or takes the rest
    private static int declared(Value function) {
        Value length = function.getMember("length");
        return length != null && length.fitsInInt() ? length.asInt() : -1;
    }

    private static <T> T bound(Value function, Class<T> type, Listed known, boolean fits) {
        JsEventLoop loop = JsEventLoop.current();
        // a context that no event loop runs is one that whoever uses it keeps to one thread with
        Handover handover = loop == null ? null : loop.handover();
        if (handover != null) {
            handover.fits = fits;
        }
        Carried carried = new Carried(loop, function, Returns.of(known.returns()), known.returns(), handover != null && handover.awaited);
        return type.cast(Objects.requireNonNull(known.by().function(type.getName(), carried), type.getName()));
    }

    // What an async iterable of JavaScript is to a Java method that takes a publisher: its items are asked for on
    // its loop, whichever thread subscribes, and leave the loop as what a function returns does
    static Publisher<@Nullable Object> iterated(JsEventLoop loop, Value iterable) {
        return subscriber -> loop.resume(JsReactorContext.of(subscriber), () -> loop.toPublisher(iterable, JsFunctions::leaving).subscribe(subscriber));
    }

    // What a caller on another thread may be handed: Java's own values, and copies of data
    static @Nullable Object leaving(Value value) {
        if (value.isNull()) {
            return null;
        }
        if (value.isHostObject()) {
            return value.asHostObject();
        }
        Object converted = value.as(Object.class);
        if (converted instanceof String || converted instanceof Number || converted instanceof Boolean || converted instanceof Character) {
            return converted;
        }
        Value guest = Value.asValue(converted);
        if (guest.isHostObject()) {
            return converted;
        }
        throw new IllegalStateException("A JavaScript object does not leave its event loop: a function returned one to Java on another thread."
            + " Return a Java object, a value or data");
    }

    // What the caller on the loop of the function is handed, as the engine would hand it over
    private static @Nullable Object staying(Value value) {
        if (value.isNull()) {
            return null;
        }
        return value.isHostObject() ? value.asHostObject() : value.as(Object.class);
    }

    private static boolean isLater(Value value) {
        return value.isHostObject() ? value.asHostObject() instanceof CompletionStage<?> : value.canInvokeMember("then");
    }

    private record Listed(JsFunctionTypes by, int parameters, Class<?> returns) {
    }

    /**
     * An argument as a Java method is given it.
     *
     * @param value The value
     * @param fits Whether a function takes as many parameters as the method of the interface it is handed over as
     * @param <T> The type of the parameter
     */
    record Converted<T>(@Nullable T value, boolean fits) {
    }

    /**
     * What the conversion of one argument is told, and tells, as the engine makes it. Of the thread of a loop.
     */
    static final class Handover {
        final boolean awaited;
        boolean fits = true;

        Handover(boolean awaited) {
            this.awaited = awaited;
        }
    }

    /**
     * What the method of a functional interface returns, which says how a call made by another thread is answered.
     */
    private enum Returns {
        NOTHING, VALUE, ANY, LATER, PUBLISHER;

        static Returns of(Class<?> type) {
            if (type == void.class) {
                return NOTHING;
            }
            if (type == Object.class) {
                return ANY;
            }
            if (type == CompletionStage.class || type == CompletableFuture.class || type == Future.class) {
                return LATER;
            }
            return type == Publisher.class ? PUBLISHER : VALUE;
        }
    }

    /**
     * A function, as the object of an interface calls it.
     *
     * @param loop The loop the function was created on, or null where no loop runs its context
     * @param function The function
     * @param returns What the interface returns
     * @param result The type the interface returns
     * @param awaited Whether a thread that calls the function waits for the promise it returns
     */
    private record Carried(@Nullable JsEventLoop loop, Value function, Returns returns, Class<?> result, boolean awaited) implements JsFunctionTypes.Call {

        @Override
        @SuppressWarnings({"unchecked", "resource"}) // the interface returns that type; the run time closes the loop of a thread
        public <R> @Nullable R call(@Nullable Object[] given) {
            JsEventLoop owner = loop;
            if (owner == null) {
                return (R) typed(function.execute(given), false);
            }
            if (JsEventLoop.current() == owner) {
                return (R) here(owner, given);
            }
            return (R) switch (returns) {
                case LATER -> owner.submit(() -> owner.toCompletableFuture(run(owner, given), JsFunctions::leaving)).thenCompose(Function.identity());
                case PUBLISHER -> (Publisher<@Nullable Object>) subscriber ->
                    owner.resume(JsReactorContext.of(subscriber), () -> owner.toPublisher(run(owner, given), JsFunctions::leaving).subscribe(subscriber));
                case NOTHING, VALUE, ANY -> {
                    try {
                        yield awaited ? JsEventLoop.waitFor(owner.group(), () -> owner.submit(() -> settled(owner, run(owner, given))).thenCompose(Function.identity()))
                            : JsEventLoop.waitFor(owner.group(), () -> owner.<@Nullable Object>submit(() -> answer(owner, run(owner, given))));
                    } catch (CompletionException e) {
                        throw JsBean.rethrow(e);
                    }
                }
            };
        }

        private Value run(JsEventLoop owner, @Nullable Object[] given) {
            @Nullable Object[] arguments = new Object[given.length];
            for (int i = 0; i < given.length; i++) {
                // the Java object that stands for an object of a TypeScript class is that object again
                arguments[i] = given[i] instanceof JsBeanHolder holder ? holder.micronautJsBean().on(owner) : JsConversions.toJs(owner, given[i]);
            }
            return function.execute(arguments);
        }

        // The call of the loop itself, which is handed what the function returned as it is
        private @Nullable Object here(JsEventLoop owner, @Nullable Object[] given) {
            Value answered = run(owner, given);
            return switch (returns) {
                case NOTHING -> watched(owner, answered);
                case LATER -> owner.toCompletableFuture(answered, JsFunctions::staying);
                case PUBLISHER -> owner.toPublisher(answered, JsFunctions::staying);
                case ANY -> isLater(answered) && !answered.isHostObject() ? owner.toCompletableFuture(answered, JsFunctions::staying) : staying(answered);
                case VALUE -> typed(notLater(answered), false);
            };
        }

        // The answer for a caller that waits on another thread
        private @Nullable Object answer(JsEventLoop owner, Value answered) {
            if (returns == Returns.NOTHING) {
                return watched(owner, answered);
            }
            if (returns == Returns.ANY && !answered.isHostObject() && isLater(answered)) {
                // a promise where Java takes any type, as a supplier of a stage does that is called again after it fails
                return owner.toCompletableFuture(answered, JsFunctions::leaving);
            }
            return typed(notLater(answered), true);
        }

        // The answer for a caller that waits on another thread for all the function does
        private CompletableFuture<@Nullable Object> settled(JsEventLoop owner, Value answered) {
            Value later = JsEventLoop.isAwaitable(answered) ? owner.awaitableToPromise(answered) : answered;
            if (isLater(later)) {
                return owner.toCompletableFuture(later, value -> returns == Returns.NOTHING ? null : typed(value, true));
            }
            return CompletableFuture.completedFuture(returns == Returns.NOTHING ? null : typed(answered, true));
        }

        // What the function returned as the type the interface returns. A caller on another thread is handed no view of
        // an object of JavaScript, as the engine makes of an array where Java declares a list
        private @Nullable Object typed(Value value, boolean leaves) {
            if (value.isNull()) {
                if (result.isPrimitive() && result != void.class) {
                    throw new IllegalStateException("The function returned nothing where Java takes a value of the type [" + result + "]");
                }
                return null;
            }
            if (result == void.class) {
                return null;
            }
            if (result == Object.class) {
                return leaves ? leaving(value) : staying(value);
            }
            Object converted = value.as(result);
            if (leaves && !(converted instanceof String || converted instanceof Number || converted instanceof Boolean || converted instanceof Character)
                && !Value.asValue(converted).isHostObject()) {
                Object copied = leaving(value);
                if (!result.isInstance(copied)) {
                    throw new ClassCastException("A function returned [" + value + "], which is no " + result.getName());
                }
                return copied;
            }
            return converted;
        }

        // A promise the function returned where Java takes nothing, as an async handler of events returns one: what
        // it fails with reaches the handler of uncaught errors of the loop, as what a timer throws does
        private @Nullable Object watched(JsEventLoop owner, Value answered) {
            if (!answered.isHostObject() && isLater(answered)) {
                owner.toCompletableFuture(answered, JsFunctions::staying).whenComplete((ignored, error) -> {
                    if (error != null) {
                        owner.uncaught(error);
                    }
                });
            }
            return null;
        }

        private Value notLater(Value answered) {
            if (returns != Returns.ANY && !answered.isHostObject() && isLater(answered)) {
                throw new IllegalStateException("The function returned a promise where Java takes the result at once."
                    + " Hand an async function to the method that takes one, or return the result");
            }
            return answered;
        }
    }
}
