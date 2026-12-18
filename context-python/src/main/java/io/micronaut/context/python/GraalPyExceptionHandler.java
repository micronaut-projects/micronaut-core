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

import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

import java.io.Serial;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * Shared exception handling for GraalPy contexts.
 */
@Internal
final class GraalPyExceptionHandler {
    static final Consumer<PolyglotException> RETHROW_HOST_RUNTIME_EXCEPTION = GraalPyExceptionHandler::rethrowHostRuntimeException;
    private static final int MAX_CACHED_CLASS_NAMES = 256;
    /** Held while a {@link PythonCallSite} is checked for and added, so that an exception gets one. */
    private static final Object CALL_SITE_LOCK = new Object();
    // the generated exception classes by class loader, which are weak keys: an application's loader is collected once it is discarded
    private static final Map<ClassLoader, ExceptionClasses> EXCEPTION_CLASSES = new WeakHashMap<>();
    private static final ClassLoader BOOTSTRAP_CLASS_LOADER_KEY = new ClassLoader(null) { };
    // a name no generated exception class of the loader has: compared by identity and never read, it refers to
    // a class of the JDK, which no application class loader can unload
    private static final WeakReference<Class<?>> UNRESOLVED = new WeakReference<>(Void.class);

    private GraalPyExceptionHandler() {
    }

    static void rethrowHostRuntimeException(PolyglotException exception) {
        RuntimeException generatedException = toGeneratedRuntimeException(exception);
        if (generatedException != null) {
            throw generatedException;
        }
        if (exception.isHostException()) {
            Throwable hostException = exception.asHostException();
            if (hostException instanceof RuntimeException runtimeException) {
                addPythonCallSite(exception, runtimeException);
                throw runtimeException;
            }
            if (hostException instanceof Error error) {
                throw error;
            }
        }
    }

    /**
     * Records the Python frames that led to a Java exception, which its own stack trace does not have:
     * it was thrown by Java code that Python called, and its trace ends at the generated or host
     * classes the call went through. The frames are added as a suppressed {@link PythonCallSite}, so
     * a log of the exception names the Python file and line. An exception that already has them, as one
     * rethrown through more than one Python call, is left as it is.
     *
     * @param exception     The polyglot exception that carries the guest frames
     * @param hostException The Java exception rethrown to the caller
     */
    static void addPythonCallSite(PolyglotException exception, Throwable hostException) {
        if (hasPythonCallSite(hostException)) {
            return;
        }
        List<StackTraceElement> pythonFrames = new ArrayList<>();
        for (PolyglotException.StackFrame frame : exception.getPolyglotStackTrace()) {
            if (frame.isGuestFrame()) {
                pythonFrames.add(frame.toHostFrame());
            }
        }
        if (pythonFrames.isEmpty()) {
            return;
        }
        PythonCallSite callSite = new PythonCallSite();
        callSite.setStackTrace(pythonFrames.toArray(StackTraceElement[]::new));
        // the same exception may cross from two contexts at once: call sites are added only here, so holding one lock
        // over the check and the addition adds one call site; it is held for nothing else
        synchronized (CALL_SITE_LOCK) {
            if (!hasPythonCallSite(hostException)) {
                hostException.addSuppressed(callSite);
            }
        }
    }

    private static boolean hasPythonCallSite(Throwable hostException) {
        for (Throwable suppressed : hostException.getSuppressed()) {
            if (suppressed instanceof PythonCallSite) {
                return true;
            }
        }
        return false;
    }

    /**
     * The failure of a Java stage as it may be handed to Python code of a context.
     * <p>
     * A Python exception raised in another context (a coroutine of a singleton awaited from an
     * event-loop context) cannot be handed over as it is: Python code reading its {@code __cause__}
     * fails with an internal GraalPy error that no {@code except} clause catches. It is replaced by a
     * Java exception with its message and stack trace; its Python type does not exist in the
     * receiving context anyway, as a synchronous call between contexts shows.
     *
     * @param context The context the failure is handed to
     * @param failure The failure
     * @return The failure, or its replacement
     */
    static @Nullable Throwable forContext(Context context, @Nullable Throwable failure) {
        Throwable unwrapped = failure;
        while ((unwrapped instanceof CompletionException || unwrapped instanceof ExecutionException) && unwrapped.getCause() != null) {
            unwrapped = unwrapped.getCause();
        }
        if (!(unwrapped instanceof PolyglotException polyglotException) || !polyglotException.isGuestException()) {
            return failure;
        }
        Value guestObject;
        try {
            guestObject = polyglotException.getGuestObject();
        } catch (IllegalStateException | UnsupportedOperationException e) {
            return failure;
        }
        if (guestObject == null || context.equals(guestObject.getContext())) {
            return failure;
        }
        RuntimeException replacement = new RuntimeException(polyglotException.getMessage());
        replacement.setStackTrace(polyglotException.getStackTrace());
        return replacement;
    }

    /**
     * Resolve the host throwable represented by a guest exception value.
     * <p>
     * Host exceptions that crossed into Python keep their identity, generated Python exception wrappers
     * are instantiated, and any other Python exception is reported as the {@link PolyglotException}
     * that {@link Value#throwException()} produces for it.
     *
     * @param exception The exception value
     * @return The throwable to report to Java
     */
    static Throwable toHostThrowable(Value exception) {
        if (exception.isHostObject() && exception.asHostObject() instanceof Throwable throwable) {
            return throwable;
        }
        if (exception.hasMembers() && exception.hasMember("java_exception")) {
            Value javaException = exception.getMember("java_exception");
            if (javaException != null && javaException.isHostObject() && javaException.asHostObject() instanceof Throwable throwable) {
                return throwable;
            }
        }
        if (exception.isException()) {
            try {
                exception.throwException();
            } catch (PolyglotException polyglotException) {
                if (polyglotException.isHostException()) {
                    return polyglotException.asHostException();
                }
                RuntimeException generated = toGeneratedRuntimeException(polyglotException);
                return generated != null ? generated : polyglotException;
            } catch (RuntimeException generatedException) {
                // The context's exception handler may already have mapped the guest exception.
                if (generatedException instanceof ValueCoercible) {
                    return generatedException;
                }
                throw generatedException;
            }
        }
        return new RuntimeException(exception.toString());
    }

    /**
     * The Java exception of a Python exception a compiled body raises, as {@link #rethrowHostRuntimeException}
     * maps one raised in Python: the Java object the Python exception is already bound to, else its
     * generated class created through the {@code Value} constructor. The generated class is the one
     * the compiled body names, which its compiled handlers catch: when it cannot be created, no other
     * exception is thrown in its place, which those handlers would let through silently, but an
     * {@link IllegalStateException} naming the class and why.
     *
     * @param generatedClass The generated class of the exception class
     * @param exception      The Python exception
     * @return The Java exception
     * @throws IllegalStateException When the generated class cannot be created for the Python exception
     */
    static RuntimeException raised(Class<?> generatedClass, Value exception) {
        RuntimeException generated = mappedException(exception, RuntimeException.class);
        if (generated != null) {
            return generated;
        }
        String why;
        if (!RuntimeException.class.isAssignableFrom(generatedClass)) {
            why = "it does not extend RuntimeException";
        } else if (!ValueCoercible.class.isAssignableFrom(generatedClass)) {
            why = "it does not implement ValueCoercible";
        } else {
            try {
                return (RuntimeException) generatedClass.getConstructor(Value.class).newInstance(exception);
            } catch (InvocationTargetException e) {
                throw constructorFailed(generatedClass.getName(), exception, e);
            } catch (NoSuchMethodException e) {
                why = "it has no public constructor taking the Value of the Python exception";
            } catch (ReflectiveOperationException | LinkageError e) {
                why = e.toString();
            }
        }
        throw new IllegalStateException("Cannot create the Java exception [" + generatedClass.getName() + "] a compiled body raises for the Python exception ["
            + exception + "]: " + why + ". The compiled handlers of the exception class catch no other exception.");
    }

    private static @Nullable RuntimeException toGeneratedRuntimeException(PolyglotException exception) {
        ClassLoader threadLoader = Thread.currentThread().getContextClassLoader();
        RuntimeException resolved = toGeneratedException(exception, RuntimeException.class, threadLoader);
        if (resolved != null) {
            return resolved;
        }
        PythonApplicationRuntime runtime = PythonApplicationRuntime.current();
        ClassLoader appLoader = runtime == null ? null : runtime.classLoader();
        if (appLoader != null && appLoader != threadLoader) {
            return toGeneratedException(exception, RuntimeException.class, appLoader);
        }
        return null;
    }

    /**
     * The exception a bridge method declaring checked exceptions rethrows for a Python exception:
     * a host exception of one of the declared types, raised in Python as is or thrown by a Java
     * call the Python code did not catch, or the generated Java exception of a Python exception
     * class extending one of the declared types.
     *
     * @param exception The exception of the Python call
     * @param classLoader The class loader of the generated classes (the context class loader of the thread
     * is the loader of the polyglot context only while Python code runs)
     * @param declaredTypes The checked exception types the bridge method declares
     * @return The exception to rethrow, or {@code null} when the Python exception is none of them
     */
    static @Nullable Throwable toDeclaredException(PolyglotException exception, ClassLoader classLoader, Class<?>[] declaredTypes) {
        if (exception.isHostException()) {
            Throwable hostException = exception.asHostException();
            for (Class<?> declaredType : declaredTypes) {
                if (declaredType.isInstance(hostException)) {
                    return hostException;
                }
            }
        }
        for (Class<?> declaredType : declaredTypes) {
            if (Throwable.class.isAssignableFrom(declaredType)) {
                Throwable generated = toGeneratedException(exception, declaredType.asSubclass(Throwable.class), classLoader);
                if (generated != null) {
                    return generated;
                }
            }
        }
        return null;
    }

    private static <T extends Throwable> @Nullable T toGeneratedException(PolyglotException exception, Class<T> exceptionType, ClassLoader classLoader) {
        Value guestObject = null;
        try {
            guestObject = exception.getGuestObject();
        } catch (IllegalStateException | UnsupportedOperationException e) {
            // Fall back to the host adapter delegate below.
        }
        if ((guestObject == null || guestObject.isNull()) && exception.isHostException()) {
            guestObject = adapterDelegate(exception.asHostException());
        }
        if (guestObject == null || guestObject.isNull()) {
            return null;
        }
        T mappedException = mappedException(guestObject, exceptionType);
        if (mappedException != null) {
            return mappedException;
        }
        for (String className : generatedWrapperCandidates(guestObject)) {
            T generatedException = instantiateGeneratedException(className, guestObject, exceptionType, classLoader);
            if (generatedException != null) {
                return generatedException;
            }
        }
        return null;
    }

    private static <T extends Throwable> @Nullable T mappedException(Value guestObject, Class<T> exceptionType) {
        try {
            Object mappedObject = guestObject.as(Object.class);
            if (exceptionType.isInstance(mappedObject) && mappedObject instanceof ValueCoercible) {
                return exceptionType.cast(mappedObject);
            }
        } catch (ClassCastException | IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
            return null;
        }
        return null;
    }

    private static Set<String> generatedWrapperCandidates(Value guestObject) {
        Set<String> candidates = new LinkedHashSet<>();
        Value metaObject = guestObject.getMetaObject();
        String simpleName = null;
        if (metaObject != null && metaObject.isMetaObject()) {
            simpleName = normalizeClassName(metaObject.getMetaSimpleName());
            addCandidate(candidates, metaObject.getMetaQualifiedName());
        }
        Value pythonClass = guestObject.hasMember("__class__") ? guestObject.getMember("__class__") : null;
        String moduleName = stringMember(pythonClass, "__module__");
        if (simpleName != null && !simpleName.isBlank()) {
            addCandidate(candidates, PythonContextRuntime.PYTHON + "." + simpleName);
            if (moduleName != null && !moduleName.isBlank()) {
                addCandidate(candidates, moduleName);
                addCandidate(candidates, moduleName + "." + simpleName);
                int lastDot = moduleName.lastIndexOf('.');
                if (lastDot > -1) {
                    addCandidate(candidates, moduleName.substring(0, lastDot) + "." + simpleName);
                }
            }
        }
        return candidates;
    }

    private static <T extends Throwable> @Nullable T instantiateGeneratedException(String className, Value guestObject, Class<T> exceptionType, @Nullable ClassLoader classLoader) {
        Class<?> exceptionClass = generatedExceptionClass(className, classLoader);
        if (exceptionClass == null || !exceptionType.isAssignableFrom(exceptionClass)) {
            return null;
        }
        try {
            Constructor<?> constructor = exceptionClass.getConstructor(Value.class);
            return exceptionType.cast(constructor.newInstance(guestObject));
        } catch (InvocationTargetException e) {
            throw constructorFailed(className, guestObject, e);
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    /**
     * The generated exception class of a name, resolved once per class loader: every Python exception
     * tries the names of its class, and most name no generated class.
     *
     * @param className The class name
     * @param classLoader The class loader
     * @return The class, or {@code null} when the loader has no generated exception class of the name
     */
    private static @Nullable Class<?> generatedExceptionClass(String className, @Nullable ClassLoader classLoader) {
        ClassLoader key = classLoader == null ? BOOTSTRAP_CLASS_LOADER_KEY : classLoader;
        ExceptionClasses classes;
        synchronized (EXCEPTION_CLASSES) {
            classes = EXCEPTION_CLASSES.computeIfAbsent(key, ignored -> new ExceptionClasses());
        }
        WeakReference<Class<?>> cached = classes.get(className);
        if (cached == UNRESOLVED) {
            return null;
        }
        Class<?> exceptionClass = cached == null ? null : cached.get();
        if (exceptionClass != null) {
            return exceptionClass;
        }
        try {
            Class<?> candidate = Class.forName(className, false, classLoader);
            if (Throwable.class.isAssignableFrom(candidate) && ValueCoercible.class.isAssignableFrom(candidate)) {
                exceptionClass = candidate;
            }
        } catch (ClassNotFoundException | LinkageError e) {
            // no class of the name: the name of a Python class without a generated Java class
        }
        // a miss stays cached while the loader lives, unless the bound evicts it: a loader gains no class later
        classes.put(className, exceptionClass == null ? UNRESOLVED : new WeakReference<>(exceptionClass));
        return exceptionClass;
    }

    /**
     * The generated constructor failed to call the Java super constructor: a programming error of
     * the Python class, not a Python exception to report as is.
     */
    private static IllegalStateException constructorFailed(String className, Value guestObject, InvocationTargetException e) {
        return new IllegalStateException("Cannot create the Java exception [" + className + "] for the Python exception ["
            + guestObject + "]: " + e.getCause(), e.getCause());
    }

    private static void addCandidate(Set<String> candidates, @Nullable String candidate) {
        String normalized = normalizeClassName(candidate);
        if (normalized != null
            && !normalized.isBlank()
            && !normalized.equals("builtins")
            && !normalized.startsWith("builtins.")) {
            candidates.add(normalized);
        }
    }

    private static @Nullable String normalizeClassName(@Nullable String className) {
        if (className == null) {
            return null;
        }
        String normalized = className.trim();
        if (normalized.startsWith("<class '") && normalized.endsWith("'>")) {
            normalized = normalized.substring(8, normalized.length() - 2);
        }
        return normalized;
    }

    private static @Nullable String stringMember(@Nullable Value value, String member) {
        if (value == null || value.isNull() || !value.hasMember(member)) {
            return null;
        }
        Value memberValue = value.getMember(member);
        if (memberValue == null || memberValue.isNull()) {
            return null;
        }
        return memberValue.isString() ? memberValue.asString() : memberValue.toString();
    }

    private static @Nullable Value adapterDelegate(Throwable hostException) {
        try {
            Field delegate = hostException.getClass().getField("this");
            if (Value.class.isAssignableFrom(delegate.getType())) {
                return (Value) delegate.get(hostException);
            }
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
        return null;
    }

    /**
     * The exception classes one class loader resolved, and the names it did not, the most recently
     * used {@value #MAX_CACHED_CLASS_NAMES} of them. A class is held weakly: it holds its class loader,
     * the weak key of this cache, which a strong reference would keep from being collected.
     */
    private static final class ExceptionClasses {
        private final Map<String, WeakReference<Class<?>>> classes = new LinkedHashMap<>(16, 0.75f, true) {
            @Serial
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, WeakReference<Class<?>>> eldest) {
                return size() > MAX_CACHED_CLASS_NAMES;
            }
        };

        synchronized @Nullable WeakReference<Class<?>> get(String className) {
            return classes.get(className);
        }

        synchronized void put(String className, WeakReference<Class<?>> exceptionClass) {
            classes.put(className, exceptionClass);
        }
    }

    /**
     * The Python frames from which Java code that threw an exception was called. Its stack trace holds only those frames.
     */
    static final class PythonCallSite extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        PythonCallSite() {
            super("Python call site", null, false, true);
        }

        @Override
        public synchronized Throwable fillInStackTrace() {
            // the stack trace is set to the Python frames
            return this;
        }
    }
}
