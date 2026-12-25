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
package example.react;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.typescript.JsEventLoop;
import io.micronaut.context.typescript.JsRuntime;
import io.micronaut.views.react.ReactContextProvider;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Context;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * Spike V1: where the React module of Micronaut Views renders. In place of its pool of contexts, every event loop of
 * the TypeScript run time has one context for rendering, beside the one that holds the application. A render that is
 * asked for on an event loop runs there; one asked for by another thread is carried to a loop, and that thread waits.
 */
@Singleton
@Requires(property = EventLoopReactContexts.ENABLED, notEquals = "false")
public final class EventLoopReactContexts implements ReactContextProvider {

    /**
     * Set to {@code false} to render in the pool of contexts the React module has by default.
     */
    public static final String ENABLED = "spike.react.event-loop-contexts";

    private final BeanProvider<JsRuntime> runtime;
    private final Map<JsEventLoop, Context> contexts = new ConcurrentHashMap<>();
    private final List<String> askedOn = new CopyOnWriteArrayList<>();
    private final List<String> renderedOn = new CopyOnWriteArrayList<>();

    EventLoopReactContexts(BeanProvider<JsRuntime> runtime) {
        this.runtime = runtime;
    }

    @Override
    public <T> T withContext(Function<Context, T> callback) {
        askedOn.add(Thread.currentThread().getName());
        JsEventLoop current = JsEventLoop.current();
        if (current != null) {
            return callback.apply(context(current));
        }
        JsEventLoop loop = runtime.get().group().next();
        try {
            return loop.submit(() -> callback.apply(context(loop))).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            throw e;
        }
    }

    /**
     * @param loop An event loop, on its thread
     * @return The context that loop renders in, created the first time it is asked for
     */
    public Context context(JsEventLoop loop) {
        renderedOn.add(Thread.currentThread().getName());
        return contexts.computeIfAbsent(loop, ignored -> loop.newContext(builder -> builder.allowHostClassLookup(name -> true)));
    }

    /**
     * @return The number of rendering contexts created so far
     */
    public int contextCount() {
        return contexts.size();
    }

    /**
     * @return The name of the thread of every request for a context, in order
     */
    public List<String> askedOn() {
        return askedOn;
    }

    /**
     * @return The name of the thread every render ran on, in order
     */
    public List<String> renderedOn() {
        return renderedOn;
    }
}
