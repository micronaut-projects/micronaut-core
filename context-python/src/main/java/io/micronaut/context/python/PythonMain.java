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
package io.micronaut.context.python;

import io.micronaut.context.python.PythonContextRuntime.PythonClassReference;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.runtime.exceptions.ApplicationStartupException;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs the static {@code main(args: list[str])} of a Python class, which the generated class declares as
 * {@code main(String[])} too, so that {@code java} starts it.
 * <p>
 * Such a method starts the application, so none is running yet whose GraalPy context it could run in. It gets a
 * context of its own then, configured with the defaults, and the application it starts builds the one that its
 * configuration describes, on the same {@linkplain GraalPyMainEngine engine} where it can. The two are separate
 * Python interpreters: each executes the modules it imports.
 * <p>
 * The context of {@code main} is closed as the method ends. While an application is running, which may still call what
 * {@code main} gave it, the context stays until that application has closed. After a failure it stays until the next
 * main method or a reset, because the exception is read from it. It has no thread that would keep the JVM alive.
 * <p>
 * Called while an application is running, {@code main} is a static method as any other.
 *
 * @author Micronaut Team
 * @since 5.4.0
 */
@Internal
public final class PythonMain {

    private static final Logger LOG = LoggerFactory.getLogger(PythonMain.class);
    private static final String EXIT_CODE = "code";
    /** Held while the context of a main method is chosen, and while its running methods are counted. */
    private static final Object LOCK = new Object();
    /** The context of the main method called last, until it is closed. */
    private static final AtomicReference<@Nullable MainContext> LAST = new AtomicReference<>();

    private PythonMain() {
    }

    /**
     * The arguments of the command line as the {@code main} of a Python class takes them.
     *
     * @param args The arguments
     * @return A list of them, which Python code may change as it may change {@code sys.argv}
     */
    @UsedByGeneratedCode
    public static List<String> arguments(String[] args) {
        return new ArrayList<>(Arrays.asList(args));
    }

    /**
     * Invoke the {@code main} of a Python class, in a context of its own when no application is running.
     *
     * @param type The generated class
     * @param classReference The Python class reference
     * @param methodName The method name
     * @param args The method arguments
     * @return The method result
     */
    @UsedByGeneratedCode
    public static Value invoke(Class<?> type, PythonClassReference classReference, String methodName, Object... args) {
        MainContext context = enter(type.getClassLoader());
        if (context == null) {
            return PythonContextRuntime.invokeStaticMethod(classReference, methodName, args);
        }
        boolean failed = true;
        try {
            Value result = context.runtime.withContextClassLoader(() -> PythonContextRuntime.invokeStaticMethod(classReference, methodName, args));
            failed = false;
            return result;
        } catch (PolyglotException e) {
            if (e.isExit()) {
                // sys.exit(): this is the main method of the process
                System.exit(exitStatus(e));
            }
            throw e;
        } finally {
            if (context.leave(failed)) {
                context.close();
            }
        }
    }

    /**
     * The context to run a main method in: the one of a main method that is running, which another thread may have
     * called, or a new one, which replaces that of a method that has ended.
     *
     * @return The context, or {@code null} when an application is running
     * @throws IllegalStateException When the main method that is running cannot see the classes of the given loader
     */
    private static @Nullable MainContext enter(ClassLoader classLoader) {
        MainContext context;
        MainContext last;
        synchronized (LOCK) {
            last = LAST.get();
            PythonApplicationRuntime installed = PythonApplicationRuntime.current();
            if (installed != null) {
                if (last == null || last.runtime != installed) {
                    return null;
                }
                if (!isVisible(classLoader, installed.classLoader())) {
                    throw new IllegalStateException("The main method of another version of the application is running: " +
                        "one JVM runs the Python code of one class loader at a time");
                }
                last.running++;
                return last;
            }
            // development mode calls the main method again for each version of the application
            context = create(classLoader);
            context.running++;
            LAST.set(context);
            PythonApplicationRuntime.install(context.runtime);
        }
        if (last != null) {
            last.close();
        }
        return context;
    }

    /**
     * Whether the classes of a loader are those the other one finds: it is the same loader, or a parent of it.
     */
    @SuppressWarnings("ReferenceEquality") // class loaders are compared by identity
    private static boolean isVisible(ClassLoader classLoader, @Nullable ClassLoader from) {
        for (ClassLoader loader = from; loader != null; loader = loader.getParent()) {
            if (loader == classLoader) {
                return true;
            }
        }
        return false;
    }

    /**
     * Closes the context of a main method that has ended, once the application that could still call what the method
     * gave it has closed.
     */
    static void applicationClosed() {
        MainContext last = LAST.get();
        if (last != null && last.isUnused()) {
            last.close();
        }
    }

    /**
     * Closes the context of a main method that has ended, as the runtime is reset: also of one that failed. When
     * contexts are reused, a reset leaves the application running, which may still use what the method gave it.
     */
    static void reset() {
        MainContext last;
        synchronized (LOCK) {
            last = LAST.get();
            if (last == null || last.running > 0 || PythonApplicationRuntime.isReuseContext() && !last.runtime.isMainUnused()) {
                return;
            }
        }
        last.close();
    }

    /**
     * The status Python ends with for a {@code SystemExit}: none is 0, a number is itself, and anything else is
     * printed and is 1. GraalPy reports 1 for each of them.
     */
    private static int exitStatus(PolyglotException exit) {
        Value exception = exit.getGuestObject();
        if (exception == null || !exception.hasMember(EXIT_CODE)) {
            return exit.getExitStatus();
        }
        Value code = exception.getMember(EXIT_CODE);
        if (code.isNull()) {
            return 0;
        }
        if (code.isBoolean()) {
            return code.asBoolean() ? 1 : 0;
        }
        // a float is no status in Python, also when it is a whole number
        if (code.fitsInLong() && !"float".equals(code.getMetaObject().getMetaSimpleName())) {
            return (int) code.asLong();
        }
        System.err.println(code);
        return 1;
    }

    private static MainContext create(ClassLoader classLoader) {
        long now = System.currentTimeMillis();
        GraalPyMainEngine engine = GraalPyMainEngine.create(classLoader);
        Context context = null;
        try {
            context = GraalPyContextFactory.buildContext(engine.hostAccess(), engine.engine(), classLoader, new GraalPyContextConfiguration(), null);
        } catch (IOException e) {
            throw new ApplicationStartupException("Failed to initialize the GraalPy context of the main method: " + e.getMessage(), e);
        } finally {
            if (context == null) {
                engine.release();
            }
        }
        LOG.debug("Created the GraalPy context of the main method in {}ms", System.currentTimeMillis() - now);
        return new MainContext(PythonApplicationRuntime.ofMain(context, classLoader), engine);
    }

    private static final class MainContext {
        private final PythonApplicationRuntime runtime;
        private final GraalPyMainEngine engine;
        private final AtomicBoolean closed = new AtomicBoolean();
        /** The main methods that run in the context, one unless a main method calls another; guarded by the lock. */
        private int running;
        /** Whether one of them failed, whose exception is read from the context; guarded by the lock. */
        private boolean failed;

        private MainContext(PythonApplicationRuntime runtime, GraalPyMainEngine engine) {
            this.runtime = runtime;
            this.engine = engine;
        }

        /**
         * Record that a main method has ended.
         *
         * @return {@code true} when nothing uses the context any more
         */
        private boolean leave(boolean failed) {
            synchronized (LOCK) {
                this.failed |= failed;
                if (--running > 0) {
                    return false;
                }
                runtime.endMain();
                return isUnused();
            }
        }

        private boolean isUnused() {
            synchronized (LOCK) {
                return !failed && runtime.isMainUnused();
            }
        }

        private void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            LAST.compareAndSet(this, null);
            // a reset may have uninstalled the runtime already
            PythonApplicationRuntime.uninstall(runtime);
            engine.withdraw();
            Context context = runtime.context();
            PythonContextRegistry.closeWhenIdleAfterCurrentFrame(context, () -> {
                try {
                    GraalPyContextFactory.closeContext(context);
                } finally {
                    engine.release();
                }
            });
        }
    }
}
