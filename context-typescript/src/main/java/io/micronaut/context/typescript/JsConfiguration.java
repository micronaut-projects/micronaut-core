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

import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;

/**
 * How the TypeScript of an application runs.
 *
 * @since 5.4.0
 */
@ConfigurationProperties(JsConfiguration.PREFIX)
@BootstrapContextCompatible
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
    private @Nullable String coverage;
    private @Nullable Duration blockedLoopWarning;
    private HostClassLookup hostClassLookup = HostClassLookup.ALL;
    private @Nullable List<String> processEnv;
    private @Nullable String serverAddressFile;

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
     * @return Which Java classes JavaScript may look up by name
     */
    public HostClassLookup getHostClassLookup() {
        return hostClassLookup;
    }

    /**
     * Sets which Java classes JavaScript may look up by name, with {@code Java.type} or through an import with the
     * {@code java:} scheme. The JavaScript of an application and of the npm packages it uses runs in one context, so
     * what is allowed is allowed to both. By default it is every class the application can load. With
     * {@link HostClassLookup#DECLARED} it is the Java types the build listed for the TypeScript of the application.
     *
     * <p>This narrows what a package reaches by a name, and is no sandbox: JavaScript calls every public method of a
     * Java object it holds, those of reflection included.</p>
     *
     * @param hostClassLookup Which classes may be looked up
     */
    public void setHostClassLookup(HostClassLookup hostClassLookup) {
        this.hostClassLookup = hostClassLookup;
    }

    /**
     * @return The names of the variables of the environment that {@code process.env} has, or null for all of them
     */
    public @Nullable List<String> getProcessEnv() {
        return processEnv;
    }

    /**
     * Sets the names of the variables of the environment that {@code process.env} has. By default it has every
     * variable of the environment of the JVM, which the npm packages of the application read as the application
     * does. An empty list leaves {@code process.env} empty.
     *
     * @param processEnv The names, or null for every variable
     */
    public void setProcessEnv(@Nullable List<String> processEnv) {
        this.processEnv = processEnv == null ? null : processEnv.stream().map(String::strip).filter(name -> !name.isEmpty()).toList();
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

    /**
     * @return The directory the application writes which lines of its TypeScript sources it ran into, or null
     */
    public @Nullable String getCoverage() {
        return coverage;
    }

    /**
     * Sets the directory the application writes a report into when it closes, of the lines of its TypeScript
     * sources that it ran: a file in the LCOV format, with each source by its path below the source directory. It
     * takes the coverage tool of GraalVM on the class path, {@code org.graalvm.tools:coverage-tool}, and is meant
     * for a run of tests, where each application writes a file of its own and what runs the tests adds them up.
     * Counting slows the JavaScript down. By default nothing is counted.
     *
     * @param coverage The directory
     */
    public void setCoverage(@Nullable String coverage) {
        this.coverage = coverage == null || coverage.isBlank() ? null : coverage.strip();
    }

    /**
     * @return The file the application writes the address of its server to once it listens, or null where it writes
     *     none
     */
    public @Nullable String getServerAddressFile() {
        return serverAddressFile;
    }

    /**
     * Sets the file the application writes the address of its primary server to once it listens, such as
     * {@code http://localhost:53124}: for what starts the application in a process of its own with
     * {@code micronaut.server.port} set to {@code -1}, and learns the port it chose from the file. The file is written
     * whole under another name and moved to its own; where it cannot be written the start of the server fails. By
     * default no file is written.
     *
     * @param serverAddressFile The file
     */
    public void setServerAddressFile(@Nullable String serverAddressFile) {
        this.serverAddressFile = serverAddressFile == null || serverAddressFile.isBlank() ? null : serverAddressFile.strip();
    }

    /**
     * Which Java classes JavaScript may look up by name.
     */
    public enum HostClassLookup {
        /**
         * Every class the application can load.
         */
        ALL,
        /**
         * The Java types the build listed for the TypeScript of the application, in
         * {@code META-INF/micronaut/typescript/java.imports}: what its modules import with the {@code java:} scheme.
         * The run time adds the few classes its own JavaScript looks up, and the Java types that the modules of the
         * application name for the annotations and interfaces they declare.
         */
        DECLARED
    }
}
