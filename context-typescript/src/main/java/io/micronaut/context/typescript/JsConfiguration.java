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
