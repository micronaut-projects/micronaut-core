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

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.annotation.Experimental;

/**
 * How the TypeScript of an application runs.
 */
@ConfigurationProperties(JsConfiguration.PREFIX)
@Experimental
public final class JsConfiguration {

    /**
     * The prefix of the configuration.
     */
    public static final String PREFIX = "micronaut.typescript";

    private int eventLoops = Runtime.getRuntime().availableProcessors();
    private boolean warmUp;
    private int workers = 4;

    /**
     * @return How many event loops run JavaScript when the application has no server whose event loops it shares
     */
    public int getEventLoops() {
        return eventLoops;
    }

    /**
     * Sets how many event loops run JavaScript in an application without a server. With the Netty server the
     * JavaScript runs on the server's event loops, and their number is the server's to configure. The default is the
     * number of processors.
     *
     * @param eventLoops The number of loops, at least one
     */
    public void setEventLoops(int eventLoops) {
        if (eventLoops < 1) {
            throw new IllegalArgumentException("An application needs at least one event loop");
        }
        this.eventLoops = eventLoops;
    }

    /**
     * @return How many worker contexts each executor may have that a method is marked to run on
     */
    public int getWorkers() {
        return workers;
    }

    /**
     * Sets how many worker contexts each executor may have that a method is marked to run on with
     * {@code @ExecuteOn}. Such a method runs in a worker context, where it may block, and as many of them run at the
     * same time as the executor has workers: a call that finds them all taken waits for one. A worker is created
     * when it is first needed, and each has the application's modules and its own object of every bean it is called
     * for, so the number is a trade of memory for blocking calls that run at once. The default is four.
     *
     * @param workers The number of workers, at least one
     */
    public void setWorkers(int workers) {
        if (workers < 1) {
            throw new IllegalArgumentException("An executor needs at least one worker context");
        }
        this.workers = workers;
    }

    /**
     * @return Whether a bean creates its JavaScript object on every event loop as soon as the bean is created
     */
    public boolean isWarmUp() {
        return warmUp;
    }

    /**
     * Sets whether a bean creates its JavaScript object on every event loop as soon as the bean is created. By default
     * each loop creates its object when the bean is first called there, so the first requests pay for it.
     *
     * @param warmUp Whether to create the objects ahead of the first call
     */
    public void setWarmUp(boolean warmUp) {
        this.warmUp = warmUp;
    }
}
