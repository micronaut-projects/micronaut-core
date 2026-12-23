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
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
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
 * of an object of a TypeScript class are carried to the loop of the object.
 *
 * <p>A call made on that loop runs there and then. One made by another thread is run by the loop: the caller waits
 * where the interface gives the result at once, and is handed a stage or a publisher where it declares one.</p>
 */
@Internal
final class JsFunctions {

    private static final String NOTHING = "void";
    private static final String OBJECT = "java.lang.Object";
    // the functional interfaces of the JDK that the declarations write as functions
    private static final JsFunctionTypes STANDARD = to -> {
        to.add(Function.class, 1, OBJECT);
        to.add(BiFunction.class, 2, OBJECT);
        to.add(UnaryOperator.class, 1, OBJECT);
        to.add(BinaryOperator.class, 2, OBJECT);
        to.add(Supplier.class, 0, OBJECT);
        to.add(Callable.class, 0, OBJECT);
        to.add(Consumer.class, 1, NOTHING);
        to.add(BiConsumer.class, 2, NOTHING);
        to.add(Runnable.class, 0, NOTHING);
        to.add(Predicate.class, 1, "boolean");
        to.add(BiPredicate.class, 2, "boolean");
        to.add(java.util.Comparator.class, 2, "int");
    };

    private JsFunctions() {
    }

    /**
     * Has a function converted to each functional interface as an object that calls it on its loop.
     *
     * @param builder The host access being built
     * @param listed The interfaces the build found, beside those of the JDK
     */
    static void register(HostAccess.Builder builder, Collection<? extends JsFunctionTypes> listed) {
        Map<Class<?>, Listed> types = new LinkedHashMap<>();
        STANDARD.list((type, parameters, returns) -> types.putIfAbsent(type, new Listed(parameters, Returns.of(returns))));
        Set<Class<?>> viewed = new LinkedHashSet<>();
        viewed.add(Object.class);
        for (JsFunctionTypes found : listed) {
            found.list(new JsFunctionTypes.Listed() {
                @Override
                public void add(Class<?> type, int parameters, String returns) {
                    types.putIfAbsent(type, new Listed(parameters, Returns.of(returns)));
                }

                @Override
                public void view(Class<?> type) {
                    viewed.add(type);
                }
            });
        }
        types.forEach((type, known) -> register(builder, type, known.parameters(), known.returns()));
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
    private static <T> void register(HostAccess.Builder builder, Class<T> type, int parameters, Returns returns) {
        if (type == Function.class) {
            builder.targetTypeMapping(Value.class, type, JsFunctions::isFunction, function -> bound(function, type, returns, true),
                HostAccess.TargetMappingPrecedence.HIGHEST);
            return;
        }
        builder.targetTypeMapping(Value.class, type, value -> isFunction(value) && declared(value) == parameters,
            function -> bound(function, type, returns, true), HostAccess.TargetMappingPrecedence.HIGH);
        builder.targetTypeMapping(Value.class, type, value -> isFunction(value) && declared(value) != parameters,
            function -> bound(function, type, returns, false), HostAccess.TargetMappingPrecedence.LOW);
    }

    /**
     * Whether a value is the function a Java object of a functional interface calls, which any thread may call: it
     * carries the call to the loop of the function.
     *
     * @param value A value
     * @return Whether it is such a function
     */
    static boolean isCarried(Value value) {
        return value.isProxyObject() && value.asProxyObject() instanceof Carried;
    }

    /**
     * The function for a method that blocks: where it returns a promise, the thread that calls it waits for the value.
     * What the method does around the call, as a transaction it ends, comes after all the function does.
     *
     * @param carried A function that {@link #isCarried(Value)}
     * @param type The functional interface
     * @param <T> The functional interface
     * @return The object Java calls
     */
    static <T> T awaited(Value carried, Class<T> type) {
        Carried function = carried.asProxyObject();
        return function.loop().bridge().asValue(new Carried(function.loop(), function.function(), function.returns(), function.fits(), true)).as(type);
    }

    /**
     * Whether an object that Java was handed for a function is of an interface whose method takes another number of
     * parameters than the function declares: an overload that takes a fitting one goes before it.
     *
     * @param converted What a value was converted to
     * @return Whether it is such an object
     */
    static boolean isMisfit(@Nullable Object converted) {
        if (converted == null) {
            return false;
        }
        Value guest = Value.asValue(converted);
        return guest.isProxyObject() && guest.asProxyObject() instanceof Carried carried && !carried.fits();
    }

    private static boolean isFunction(@Nullable Value value) {
        return value != null && value.canExecute() && !value.isHostObject() && !value.isProxyObject();
    }

    // The number of parameters a function declares, before the first that has a default or takes the rest
    private static int declared(Value function) {
        Value length = function.getMember("length");
        return length != null && length.fitsInInt() ? length.asInt() : -1;
    }

    private static <T> T bound(Value function, Class<T> type, Returns returns, boolean fits) {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            // a context that no event loop runs: whoever uses it keeps to one thread
            ProxyExecutable direct = function::execute;
            return function.getContext().asValue(direct).as(type);
        }
        // The object Java holds is made in a context of its own, which any thread may enter: one made in the context
        // of the loop would enter that context on the calling thread before the call could be carried anywhere
        return loop.bridge().asValue(new Carried(loop, function, returns, fits, false)).as(type);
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
        return value.isHostObject() ? value.asHostObject() instanceof java.util.concurrent.CompletionStage<?> : value.canInvokeMember("then");
    }

    private record Listed(int parameters, Returns returns) {
    }

    /**
     * What the method of a functional interface returns, which says how a call made by another thread is answered.
     */
    private enum Returns {
        NOTHING, VALUE, ANY, LATER, PUBLISHER;

        static Returns of(String type) {
            return switch (type) {
                case JsFunctions.NOTHING -> NOTHING;
                case OBJECT -> ANY;
                case "java.util.concurrent.CompletionStage", "java.util.concurrent.CompletableFuture", "java.util.concurrent.Future" -> LATER;
                case "org.reactivestreams.Publisher" -> PUBLISHER;
                default -> VALUE;
            };
        }
    }

    /**
     * A function, as the object Java calls.
     *
     * @param loop The loop the function was created on
     * @param function The function
     * @param returns What the interface returns
     * @param fits Whether the method of the interface takes as many parameters as the function declares
     * @param awaited Whether a thread that calls the function waits for the promise it returns
     */
    private record Carried(JsEventLoop loop, Value function, Returns returns, boolean fits, boolean awaited) implements ProxyExecutable {

        @Override
        @SuppressWarnings("resource") // the loop of the calling thread is the run time's, which closes it
        public @Nullable Object execute(Value... arguments) {
            @Nullable Object[] given = new Object[arguments.length];
            for (int i = 0; i < arguments.length; i++) {
                Value argument = arguments[i];
                if (argument.isNull()) {
                    given[i] = null;
                } else if (argument.isHostObject()) {
                    given[i] = argument.asHostObject();
                } else if (argument.isString() || argument.isNumber() || argument.isBoolean()) {
                    given[i] = argument.as(Object.class);
                } else {
                    // an object of JavaScript that passed through Java: its loop is given it back
                    given[i] = argument;
                }
            }
            if (JsEventLoop.current() == loop) {
                return here(given);
            }
            return switch (returns) {
                case LATER -> loop.submit(() -> loop.toCompletableFuture(call(given), JsFunctions::leaving)).thenCompose(Function.identity());
                case PUBLISHER -> (Publisher<@Nullable Object>) subscriber ->
                    loop.resume(JsReactorContext.of(subscriber), () -> loop.toPublisher(call(given), JsFunctions::leaving).subscribe(subscriber));
                case NOTHING, VALUE, ANY -> {
                    try {
                        yield awaited ? JsEventLoop.waitFor(() -> loop.submit(() -> settled(call(given))).thenCompose(Function.identity()))
                            : JsEventLoop.waitFor(() -> loop.<@Nullable Object>submit(() -> answer(call(given))));
                    } catch (CompletionException e) {
                        throw JsBean.rethrow(e);
                    }
                }
            };
        }

        private Value call(@Nullable Object[] given) {
            @Nullable Object[] arguments = new Object[given.length];
            for (int i = 0; i < given.length; i++) {
                // the Java object that stands for an object of a TypeScript class is that object again
                arguments[i] = given[i] instanceof Value ? given[i]
                    : given[i] instanceof JsBeanHolder holder ? holder.micronautJsBean().on(loop) : JsConversions.toJs(loop, given[i]);
            }
            return function.execute(arguments);
        }

        // The call of the loop itself, which is handed what the function returned as it is
        private @Nullable Object here(@Nullable Object[] given) {
            Value result = call(given);
            return switch (returns) {
                case NOTHING -> watched(result);
                case LATER -> loop.toCompletableFuture(result, JsFunctions::staying);
                case PUBLISHER -> loop.toPublisher(result, JsFunctions::staying);
                case ANY -> isLater(result) && !result.isHostObject() ? loop.toCompletableFuture(result, JsFunctions::staying) : staying(result);
                case VALUE -> staying(notLater(result));
            };
        }

        // The answer for a caller that waits on another thread
        private @Nullable Object answer(Value result) {
            if (returns == Returns.NOTHING) {
                return watched(result);
            }
            if (returns == Returns.ANY && !result.isHostObject() && isLater(result)) {
                // a promise where Java takes any type, as a supplier of a stage does that is called again after it fails
                return loop.toCompletableFuture(result, JsFunctions::leaving);
            }
            return leaving(notLater(result));
        }

        // The answer for a caller that waits on another thread for all the function does
        private CompletableFuture<@Nullable Object> settled(Value result) {
            Value later = JsEventLoop.isAwaitable(result) ? loop.awaitableToPromise(result) : result;
            if (isLater(later)) {
                return loop.toCompletableFuture(later, value -> returns == Returns.NOTHING ? null : leaving(value));
            }
            return CompletableFuture.completedFuture(returns == Returns.NOTHING ? null : leaving(result));
        }

        // A promise the function returned where Java takes nothing, as an async handler of events returns one: what
        // it fails with reaches the handler of uncaught errors of the loop, as what a timer throws does
        private @Nullable Object watched(Value result) {
            if (!result.isHostObject() && isLater(result)) {
                loop.toCompletableFuture(result, JsFunctions::staying).whenComplete((ignored, error) -> {
                    if (error != null) {
                        loop.uncaught(error);
                    }
                });
            }
            return null;
        }

        private Value notLater(Value result) {
            if (returns != Returns.ANY && !result.isHostObject() && isLater(result)) {
                throw new IllegalStateException("The function returned a promise where Java takes the result at once."
                    + " Hand an async function to the method that takes one, or return the result");
            }
            return result;
        }
    }
}
