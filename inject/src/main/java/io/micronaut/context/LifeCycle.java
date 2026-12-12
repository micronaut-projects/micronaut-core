/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.context;
import java.io.Closeable;
import java.util.concurrent.CompletionStage;

/**
 * A life cycle interface providing a start method and extending Closeable which provides a close() method for
 * termination.
 * <p>
 * Components can implement this interface
 *
 * @param <T> The type
 * @author Graeme Rocher
 * @since 1.0
 */
public interface LifeCycle<T extends LifeCycle<T>> extends Closeable, AutoCloseable {

    /**
     * @return Whether the component is running
     */
    boolean isRunning();

    /**
     * Starts the lifecyle component.
     *
     * @return This lifecycle component
     */
    default T start() {
        return (T) this;
    }

    /**
     * Stops the life cycle component.
     *
     * @return This lifecycle component
     */
    default T stop() {
        return (T) this;
    }

    /**
     * Starts the lifecycle component without blocking the caller: the returned stage completes once {@link #start()}
     * returned, or with the exception it threw.
     *
     * <p>Waiting meanwhile, such as for a lifecycle method of an eager bean that completes asynchronously, does not
     * hold the caller. How is an implementation detail, which may change: currently, {@link #start()} runs as it
     * is, on a virtual thread.</p>
     *
     * @return The stage that completes with this lifecycle component once started
     * @since 5.4.0
     */
    default CompletionStage<T> startAsync() {
        return VirtualThreadCall.run(this::start);
    }

    /**
     * Stops the lifecycle component without blocking the caller: the returned stage completes once {@link #stop()}
     * returned, or with the exception it threw.
     *
     * <p>Waiting meanwhile, such as for a {@code @PreDestroy} method that completes asynchronously, does not hold the
     * caller. How is an implementation detail, which may change: currently, {@link #stop()} runs as it is, on a
     * virtual thread.</p>
     *
     * @return The stage that completes with this lifecycle component once stopped
     * @since 5.4.0
     */
    default CompletionStage<T> stopAsync() {
        return VirtualThreadCall.run(this::stop);
    }

    /**
     * Delegates to {@link #stop()}.
     */
    @Override
    default void close() {
        stop();
    }

    /**
     * Refreshes the current life cycle object. Effectively this calls {@link #stop()} followed by {@link #start()}.
     *
     * @return This lifecycle component
     */
    default T refresh() {
        stop();
        start();
        return (T) this;
    }
}
