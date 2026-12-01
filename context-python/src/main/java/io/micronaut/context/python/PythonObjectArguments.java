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

import io.micronaut.aop.InterceptedProxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;

/**
 * The arguments of a Python method call from a generated bridge, with every introspected wrapper (a
 * {@code @Serdeable} or {@code @Introspected} dataclass that Java created or deserialized) replaced
 * by its Python object in the context of the call.
 * <p>
 * Python code then receives an instance of its own class rather than the Java proxy of one:
 * {@code type(body)} is the dataclass, {@code dataclasses.is_dataclass(body)} and
 * {@code dataclasses.asdict(body)} work, and an attribute that is {@code None} is the {@code None}
 * of the context. A pooled bridge passes such arguments the same way. The arguments of one call are
 * converted in one conversion scope, so a wrapper passed twice from another context becomes one
 * copy, received as both arguments.
 * <p>
 * The object is handed over as Python is handed the elements of a Java collection
 * ({@link PythonHostMembers}): it is associated with its wrapper, so an attribute the method assigns
 * reaches the wrapper as it is written (also on a copy made in another context) and Java finds the
 * wrapper again when the object is passed back to it. Unlike an element, the object gets no JavaBean
 * accessor aliases ({@code getName()}, {@code setCount()}): the method uses its attributes.
 * <p>
 * The Java fields of an introspected wrapper hold its state for Java (getters read them). An
 * assignment that does not go through the wrapper or the hand-over (an object that cannot keep the
 * back-reference, a write that bypasses {@code __setattr__}) is written back too: once the call
 * completes, the properties whose attribute now holds another object are written back to the
 * fields, as an assignment made through the wrapper would have been. A call completes
 * when the method returns or, for an {@code async def}, when its coroutine does. The object the
 * call received is the wrapper's own, which the wrapper keeps handing to Python, so later calls see
 * the same object and the changes made to it. Calls that overlap on one wrapper (an
 * {@code async def} suspended while another call runs) compare the attributes with what the last of
 * them wrote back, so the call that completes last leaves its values in the fields.
 * <p>
 * Not passed as Python objects: an AOP proxy, whose Python object would bypass the interceptors,
 * and a wrapper generated before the write-back existed (it declares no property names), whose
 * fields would go stale. A pooled call also passes such a wrapper as the wrapper when its Python
 * object belongs to the context of the call.
 */
final class PythonObjectArguments {

    private static final String SYNC_AFTER = "__micronaut_sync_after";

    /**
     * The write-back state of the wrappers that calls in flight received the Python objects of, so
     * that calls overlapping on one wrapper (an {@code async def} suspended while another call runs)
     * compare the attributes with what the last of them wrote back rather than with what each saw
     * when it started.
     */
    private static final Map<WrapperKey, SyncedWrapper> IN_FLIGHT = new ConcurrentHashMap<>();

    private final Context context;
    private final Object[] arguments;
    private final List<SyncedWrapper> writtenBack;
    private final AtomicBoolean synced = new AtomicBoolean();

    private PythonObjectArguments(Context context, Object[] arguments, List<SyncedWrapper> writtenBack) {
        this.context = context;
        this.arguments = arguments;
        this.writtenBack = writtenBack;
    }

    /**
     * Replaces the introspected wrappers among the arguments of a call by their Python objects.
     *
     * @param context The context of the Python method
     * @param arguments The arguments of the bridge
     * @param coerceAll Whether every argument still has to be converted to the context (a pooled
     *                  bridge passes its arguments as they are), rather than the wrappers alone
     * @return The arguments to pass to Python
     */
    static PythonObjectArguments of(Context context, Object[] arguments, boolean coerceAll) {
        if (!coerceAll && firstWrapper(arguments) < 0) {
            return new PythonObjectArguments(context, arguments, List.of());
        }
        return PythonCoercion.withConversionScope(context, () -> {
            handOverWrappers(context, arguments);
            Object[] pythonArguments = coerceAll
                ? PythonCoercion.coerceArgumentsToContext(context, arguments)
                : arguments.clone();
            List<SyncedWrapper> writtenBack = new ArrayList<>(1);
            for (int i = 0; i < arguments.length; i++) {
                Object argument = arguments[i];
                if (isPassedAsPythonObject(argument)) {
                    PooledValueCoercible wrapper = (PooledValueCoercible) argument;
                    if (!coerceAll) {
                        pythonArguments[i] = PythonCoercion.coercePooledValue(wrapper, context);
                    }
                    SyncedWrapper syncedWrapper = acquire(wrapper, pythonArguments[i]);
                    if (syncedWrapper != null) {
                        writtenBack.add(syncedWrapper);
                    }
                } else if (coerceAll && isKeptAsWrapper(argument, context)) {
                    // the conversion to the context unwrapped it: pass the wrapper, as the bridge of a
                    // bean of one context does, so that attribute writes reach its fields
                    pythonArguments[i] = argument;
                }
            }
            return new PythonObjectArguments(context, pythonArguments, writtenBack);
        });
    }

    /**
     * Hands the Python objects of the wrappers among the arguments over as a collection hands over its
     * elements ({@link PythonHostMembers#handedOverArgument(Context, ValueCoercible)}), within the
     * conversion scope of the call, so that the conversion of the arguments passes those objects: an
     * attribute the method assigns reaches the wrapper as it is written, also on a copy made in the
     * context, and Java finds the wrapper again when the object is passed back. No JavaBean accessor
     * aliases are installed on the class of the object.
     *
     * @param context The context of the Python method
     * @param arguments The arguments of the bridge
     */
    private static void handOverWrappers(Context context, Object[] arguments) {
        Set<Object> handedOver = null;
        for (Object argument : arguments) {
            if (!isPassedAsPythonObject(argument)) {
                continue;
            }
            if (handedOver == null) {
                handedOver = Collections.newSetFromMap(new IdentityHashMap<>());
            }
            if (handedOver.add(argument)) {
                PooledValueCoercible wrapper = (PooledValueCoercible) argument;
                Value object = PythonHostMembers.handedOverArgument(context, wrapper);
                if (object != null) {
                    PythonCoercion.rememberPooledValue(wrapper, context, object);
                }
            }
        }
    }

    /**
     * The write-back state of a wrapper whose Python object a call receives, shared with the calls in
     * flight that received it too.
     *
     * @param wrapper The wrapper
     * @param pythonArgument What the call receives in its place
     * @return The state, or {@code null} when the attributes of what the call receives are not the
     * wrapper's (a copy made in another context, which reports its writes as it is handed over) or the
     * wrapper keeps none in fields
     */
    private static @Nullable SyncedWrapper acquire(PooledValueCoercible wrapper, @Nullable Object pythonArgument) {
        if (!(wrapper instanceof ValueCoercible.GeneratedPropertyMembers members)
            || !(pythonArgument instanceof Value pythonObject)
            || !pythonObject.equals(wrapper.asPolyglotValue())) {
            return null;
        }
        String[] names = members.micronautValueCoerciblePropertyNames();
        if (names == null || names.length == 0) {
            return null;
        }
        Value[] current = new Value[names.length];
        for (int j = 0; j < names.length; j++) {
            current[j] = pythonObject.getMember(names[j]);
        }
        return IN_FLIGHT.compute(new WrapperKey(members), (key, existing) -> {
            SyncedWrapper state = existing != null ? existing : new SyncedWrapper(key, members, pythonObject, names, current);
            state.calls++;
            return state;
        });
    }

    private static int firstWrapper(Object[] arguments) {
        for (int i = 0; i < arguments.length; i++) {
            if (isPassedAsPythonObject(arguments[i])) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Whether an argument is passed as its Python object: an introspected wrapper, except an AOP
     * proxy, whose Python object would bypass the interceptors, and a wrapper generated without
     * property names, whose fields could not be written back.
     */
    private static boolean isPassedAsPythonObject(@Nullable Object argument) {
        return argument instanceof PooledValueCoercible
            && !(argument instanceof InterceptedProxy<?>)
            && !isGeneratedWithoutPropertyNames(argument);
    }

    /**
     * Whether a pooled call passes an argument as the wrapper rather than as what the conversion to
     * the context made of it: a wrapper generated without property names whose Python object belongs
     * to the context, as the bridge of a bean of one context passes it.
     */
    private static boolean isKeptAsWrapper(@Nullable Object argument, Context context) {
        return argument instanceof PooledValueCoercible wrapper
            && !(argument instanceof InterceptedProxy<?>)
            && isGeneratedWithoutPropertyNames(argument)
            && PythonCoercion.isValueInContext(wrapper.asPolyglotValue(), context);
    }

    private static boolean isGeneratedWithoutPropertyNames(@Nullable Object argument) {
        return argument instanceof ValueCoercible.GeneratedPropertyMembers members
            && members.micronautValueCoerciblePropertyNames() == null;
    }

    /**
     * @return The arguments to pass to the Python method
     */
    Object[] arguments() {
        return arguments;
    }

    /**
     * Makes the call and writes the reassigned attributes back once it completes: when it returns
     * or fails, or, when it returns a coroutine (an {@code async def}, whose body has not run yet),
     * when the coroutine completes. The coroutine is then replaced by one that awaits it.
     *
     * @param call The call of the Python method with {@link #arguments()}
     * @return The result of the call
     */
    Value call(Supplier<Value> call) {
        if (writtenBack.isEmpty()) {
            return call.get();
        }
        boolean syncScheduled = false;
        try {
            Value result = PythonContextRuntime.helper(context, SYNC_AFTER).execute(call.get(), (ProxyExecutable) ignored -> {
                syncWrappers();
                return null;
            });
            syncScheduled = true;
            return result;
        } finally {
            if (!syncScheduled) {
                syncWrappers();
            }
        }
    }

    /**
     * Writes the attributes the Python method reassigned back to the fields of the wrappers it
     * received the objects of, once per call.
     */
    private void syncWrappers() {
        if (!synced.compareAndSet(false, true)) {
            return;
        }
        for (SyncedWrapper wrapper : writtenBack) {
            try {
                wrapper.sync();
            } finally {
                wrapper.release();
            }
        }
    }

    /**
     * The identity of a wrapper, whose own {@code equals} may compare the state of its Python object.
     *
     * @param wrapper The wrapper
     */
    private record WrapperKey(Object wrapper) {
        @Override
        public boolean equals(Object o) {
            return o instanceof WrapperKey other && other.wrapper == wrapper;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(wrapper);
        }
    }

    /**
     * A wrapper whose Python object calls in flight receive, with the attributes it keeps in fields
     * and their values as last synchronised with the fields: when the first of the calls started, or
     * when one of them last wrote an attribute back.
     */
    private static final class SyncedWrapper {
        private final WrapperKey key;
        private final ValueCoercible.GeneratedPropertyMembers members;
        private final Value pythonObject;
        private final String[] names;
        private final @Nullable Value[] synced;
        private int calls;

        private SyncedWrapper(WrapperKey key, ValueCoercible.GeneratedPropertyMembers members, Value pythonObject, String[] names, @Nullable Value[] synced) {
            this.key = key;
            this.members = members;
            this.pythonObject = pythonObject;
            this.names = names;
            this.synced = synced;
        }

        /**
         * Writes back the attributes that now hold another object than the one last synchronised.
         */
        synchronized void sync() {
            for (int j = 0; j < names.length; j++) {
                Value after = pythonObject.getMember(names[j]);
                if (after != null && !after.equals(synced[j])) {
                    members.micronautValueCoerciblePutMember(names[j], after);
                    synced[j] = after;
                }
            }
        }

        /**
         * Ends a call that received the object, forgetting the state once no call is in flight.
         */
        void release() {
            IN_FLIGHT.computeIfPresent(key, (k, state) -> --state.calls == 0 ? null : state);
        }
    }
}
