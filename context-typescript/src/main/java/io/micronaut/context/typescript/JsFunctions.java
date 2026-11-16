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
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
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
        for (Class<?> type : List.of(Function.class, BiFunction.class, UnaryOperator.class, BinaryOperator.class, Supplier.class, Callable.class)) {
            to.add(type, OBJECT);
        }
        for (Class<?> type : List.of(Consumer.class, BiConsumer.class, Runnable.class)) {
            to.add(type, NOTHING);
        }
        to.add(Predicate.class, "boolean");
        to.add(BiPredicate.class, "boolean");
        to.add(java.util.Comparator.class, "int");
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
        Map<Class<?>, Returns> types = new LinkedHashMap<>();
        STANDARD.list((type, returns) -> types.putIfAbsent(type, Returns.of(returns)));
        for (JsFunctionTypes found : listed) {
            found.list((type, returns) -> types.putIfAbsent(type, Returns.of(returns)));
        }
        types.forEach((type, returns) -> register(builder, type, returns));
    }

    private static <T> void register(HostAccess.Builder builder, Class<T> type, Returns returns) {
        // Low precedence leaves the choice among the overloads of a Java method as the engine makes it for a function,
        // and is still applied before the conversion of the engine, which would call the function on any thread. The
        // engine prefers java.util.function.Function to another functional interface, which the declarations of
        // the Java types count on: it keeps that place.
        builder.targetTypeMapping(Value.class, type, JsFunctions::isFunction, function -> bound(function, type, returns),
            type == Function.class ? HostAccess.TargetMappingPrecedence.HIGH : HostAccess.TargetMappingPrecedence.LOW);
    }

    private static boolean isFunction(@Nullable Value value) {
        return value != null && value.canExecute() && !value.isHostObject() && !value.isProxyObject();
    }

    private static <T> T bound(Value function, Class<T> type, Returns returns) {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            // a context that no event loop runs: whoever uses it keeps to one thread
            ProxyExecutable direct = function::execute;
            return function.getContext().asValue(direct).as(type);
        }
        // The object Java holds is made in a context of its own, which any thread may enter: one made in the context
        // of the loop would enter that context on the calling thread before the call could be carried anywhere
        return loop.bridge().asValue(new Carried(loop, function, returns)).as(type);
    }

    // What a caller on another thread may be handed: Java's own values, and copies of data
    @SuppressWarnings("NullAway") // a converter may give null, which the neutral interface does not say
    private static Object leaving(Value value) {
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
    @SuppressWarnings("NullAway") // a converter may give null, which the neutral interface does not say
    private static Object staying(Value value) {
        if (value.isNull()) {
            return null;
        }
        return value.isHostObject() ? value.asHostObject() : value.as(Object.class);
    }

    private static boolean isLater(Value value) {
        return value.isHostObject() ? value.asHostObject() instanceof java.util.concurrent.CompletionStage<?> : value.canInvokeMember("then");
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
     */
    private record Carried(JsEventLoop loop, Value function, Returns returns) implements ProxyExecutable {

        @Override
        public @Nullable Object execute(Value... arguments) {
            Object[] given = new Object[arguments.length];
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
                    loop.execute(() -> loop.toPublisher(call(given), JsFunctions::leaving).subscribe(subscriber));
                case NOTHING, VALUE, ANY -> {
                    try {
                        yield loop.submit(() -> answer(call(given))).join();
                    } catch (CompletionException e) {
                        throw JsBean.rethrow(e);
                    }
                }
            };
        }

        private Value call(Object[] given) {
            Object[] arguments = new Object[given.length];
            for (int i = 0; i < given.length; i++) {
                arguments[i] = given[i] instanceof Value ? given[i] : JsConversions.toJs(loop, given[i]);
            }
            return function.execute(arguments);
        }

        // The call of the loop itself, which is handed what the function returned as it is
        private @Nullable Object here(Object[] given) {
            Value result = call(given);
            return switch (returns) {
                case NOTHING -> null;
                case LATER -> loop.toCompletableFuture(result, JsFunctions::staying);
                case PUBLISHER -> loop.toPublisher(result, JsFunctions::staying);
                case ANY -> isLater(result) && !result.isHostObject() ? loop.toCompletableFuture(result, JsFunctions::staying) : staying(result);
                case VALUE -> staying(notLater(result));
            };
        }

        // The answer for a caller that waits on another thread
        private @Nullable Object answer(Value result) {
            return returns == Returns.NOTHING ? null : leaving(notLater(result));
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
