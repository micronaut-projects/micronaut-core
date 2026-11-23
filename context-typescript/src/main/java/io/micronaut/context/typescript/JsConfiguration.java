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
import org.jspecify.annotations.Nullable;

import java.time.Duration;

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
    private @Nullable String inspect;
    private boolean inspectSuspend;
    private @Nullable Duration blockedLoopWarning;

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

    /**
     * @return How long an event loop may take to come back before a warning is logged, or null where the environment
     *     decides
     */
    public @Nullable Duration getBlockedLoopWarning() {
        return blockedLoopWarning;
    }

    /**
     * Sets how long an event loop may take to come back before a warning is logged with what its thread is doing:
     * JavaScript that does not return, or a Java call it makes that blocks, holds up every request of the loop. By
     * default a loop is watched in the {@code dev} environment alone, with a limit of two seconds. Zero switches the
     * watch off. A watched loop is handed a task that does nothing twice in that time.
     *
     * @param blockedLoopWarning The limit, or zero for no watch
     */
    public void setBlockedLoopWarning(@Nullable Duration blockedLoopWarning) {
        this.blockedLoopWarning = blockedLoopWarning;
    }

    /**
     * @return The port, or the host and the port, a debugger attaches to, or null where none can
     */
    public @Nullable String getInspect() {
        return inspect;
    }

    /**
     * Sets where a debugger that speaks the protocol of Chrome DevTools attaches to the JavaScript of the application,
     * as {@code 9229}: the value is the one the {@code inspect} option of GraalVM takes. It takes the inspector of GraalVM on the class path,
     * {@code org.graalvm.polyglot:inspect}, and is meant for development: whoever reaches the port runs code in the
     * application. The debugger shows the JavaScript the compiler emitted, on every event loop. By default no
     * debugger can attach.
     *
     * @param inspect The port, or the host and the port
     */
    public void setInspect(@Nullable String inspect) {
        this.inspect = inspect == null || inspect.isBlank() ? null : inspect.strip();
    }

    /**
     * @return Whether the JavaScript waits for a debugger before it runs its first statement
     */
    public boolean isInspectSuspend() {
        return inspectSuspend;
    }

    /**
     * Sets whether the JavaScript waits for a debugger before it runs its first statement, so that the start of the
     * application can be stepped through. By default it does not wait.
     *
     * @param inspectSuspend Whether to wait for a debugger
     */
    public void setInspectSuspend(boolean inspectSuspend) {
        this.inspectSuspend = inspectSuspend;
    }
}
