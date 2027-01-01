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
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.util.ArrayUtils;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * The timers of an event loop: {@code setTimeout}, {@code setInterval}, their {@code clear} functions and
 * {@code setImmediate}, as Node.js has them. A timer runs its callback on the loop's thread, in the context the
 * callback belongs to, with the propagated context of the call that started it. Used on the loop's thread alone.
 */
@Internal
final class JsTimers {

    // the longest delay Node.js waits for: a longer one, as one that is no number, is a millisecond
    private static final double LONGEST_DELAY = Integer.MAX_VALUE;

    private final JsEventLoop loop;
    private final ScheduledExecutorService executor;
    private final Map<Integer, ScheduledFuture<?>> timers = new HashMap<>();
    private int lastTimer;
    // the immediates that have not run
    private int immediates;

    /**
     * @param loop The loop
     * @param executor What runs the tasks of the loop, and schedules them
     */
    JsTimers(JsEventLoop loop, ScheduledExecutorService executor) {
        this.loop = loop;
        this.executor = executor;
    }

    /**
     * Gives a context the functions of the timers.
     *
     * @param global The global object of the context
     */
    void install(Value global) {
        global.putMember("setTimeout", (ProxyExecutable) arguments -> start(arguments, false));
        global.putMember("setInterval", (ProxyExecutable) arguments -> start(arguments, true));
        global.putMember("clearTimeout", (ProxyExecutable) this::clear);
        global.putMember("clearInterval", (ProxyExecutable) this::clear);
        global.putMember("setImmediate", (ProxyExecutable) this::immediate);
    }

    /**
     * Cancels the timers that have not fired.
     */
    void cancelAll() {
        timers.values().forEach(timer -> timer.cancel(false));
        timers.clear();
    }

    /**
     * @return Whether a callback is yet to run
     */
    boolean pending() {
        return immediates > 0 || !timers.isEmpty();
    }

    private Object start(Value[] arguments, boolean repeat) {
        Value callback = callback(arguments, repeat ? "setInterval" : "setTimeout");
        long delay = delay(arguments.length > 1 ? arguments[1] : null);
        Object[] callbackArguments = arguments.length > 2 ? Arrays.copyOfRange(arguments, 2, arguments.length) : ArrayUtils.EMPTY_OBJECT_ARRAY;
        int id = nextId();
        // the callback runs with the propagated context of the call that started the timer
        PropagatedContext context = JsPropagation.current();
        Runnable run = JsPropagation.carry(context, () -> {
            if (!repeat) {
                timers.remove(id);
            }
            callback.executeVoid(callbackArguments);
        });
        Runnable task = () -> {
            // an executor that orders its tasks by the time they are due at runs a timer that came due during a task
            // before what that task queued, and Node.js reports what a task left behind before it runs the next timer
            loop.runAfterTask();
            // the handler that is told of it may clear this timer, as any before its callback starts
            if (timers.containsKey(id)) {
                loop.guarded(run, context);
            }
        };
        timers.put(id, repeat
            ? executor.scheduleAtFixedRate(task, delay, delay, TimeUnit.MILLISECONDS)
            : executor.schedule(task, delay, TimeUnit.MILLISECONDS));
        return id;
    }

    // The number of a timer, which is never 0, a number JavaScript takes for false, nor that of a timer that has
    // not fired yet, after the numbers have gone round
    private int nextId() {
        do {
            lastTimer = lastTimer == Integer.MAX_VALUE ? 1 : lastTimer + 1;
        } while (timers.containsKey(lastTimer));
        return lastTimer;
    }

    private @Nullable Object clear(Value[] arguments) {
        if (arguments.length > 0 && arguments[0].fitsInInt()) {
            ScheduledFuture<?> timer = timers.remove(arguments[0].asInt());
            if (timer != null) {
                timer.cancel(false);
            }
        }
        return null;
    }

    private @Nullable Object immediate(Value[] arguments) {
        Value callback = callback(arguments, "setImmediate");
        Object[] callbackArguments = arguments.length > 1 ? Arrays.copyOfRange(arguments, 1, arguments.length) : ArrayUtils.EMPTY_OBJECT_ARRAY;
        loop.execute(() -> {
            immediates--;
            // queued while the task ran, and so before what the task left behind as it ended
            loop.runAfterTask();
            callback.executeVoid(callbackArguments);
        });
        immediates++;
        return null;
    }

    // What a timer calls, which has to be a function, as Node.js says
    private static Value callback(Value[] arguments, String function) {
        if (arguments.length == 0 || !arguments[0].canExecute()) {
            throw new IllegalArgumentException("The \"callback\" argument of " + function + " must be of type function. Received "
                + (arguments.length == 0 ? "undefined" : arguments[0].toString()));
        }
        return arguments[0];
    }

    /**
     * The delay of a timer in milliseconds, as Node.js reads it: the number the value is, as {@code "100"} is 100,
     * and a millisecond for one under a millisecond, for one that is longer than Node.js waits and for one that is
     * no number.
     *
     * @param given What the delay was given as, or {@code null} for nothing
     * @return The delay
     */
    static long delay(@Nullable Value given) {
        double delay = given == null ? 1 : number(given);
        return delay >= 1 && delay <= LONGEST_DELAY ? (long) delay : 1;
    }

    // The number JavaScript takes a value for, as far as a delay is concerned
    private static double number(Value value) {
        if (value.isNull()) {
            // undefined is NaN and null is 0: a millisecond either way
            return 0;
        }
        if (value.isBoolean()) {
            return value.asBoolean() ? 1 : 0;
        }
        if (value.isNumber()) {
            return value.fitsInDouble() ? value.asDouble() : Double.NaN;
        }
        if (value.isString()) {
            String text = value.asString().strip();
            if (text.isEmpty()) {
                return 0;
            }
            try {
                return Double.parseDouble(text);
            } catch (NumberFormatException e) {
                return Double.NaN;
            }
        }
        return Double.NaN;
    }
}
