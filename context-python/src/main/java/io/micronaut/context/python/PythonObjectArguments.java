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
import java.util.List;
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
 * The Java fields of an introspected wrapper hold its state for Java (getters read them). Python
 * code that assigns an attribute of the object it received does not go through the wrapper, so
 * once the call completes, the properties whose attribute now holds another object are written
 * back to the fields, as an assignment made through the wrapper would have been. A call completes
 * when the method returns or, for an {@code async def}, when its coroutine does. The object the
 * call received is the wrapper's own, which the wrapper keeps handing to Python, so later calls see
 * the same object and the changes made to it.
 * <p>
 * Not passed as Python objects: an AOP proxy, whose Python object would bypass the interceptors,
 * and a wrapper generated before the write-back existed (it declares no property names), whose
 * fields would go stale.
 */
final class PythonObjectArguments {

    private static final String SYNC_AFTER = "__micronaut_sync_after";

    private final Context context;
    private final Object[] arguments;
    private final List<WrittenBack> writtenBack;

    private PythonObjectArguments(Context context, Object[] arguments, List<WrittenBack> writtenBack) {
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
            Object[] pythonArguments = coerceAll
                ? PythonCoercion.coerceArgumentsToContext(context, arguments)
                : arguments.clone();
            List<WrittenBack> writtenBack = new ArrayList<>(1);
            for (int i = 0; i < arguments.length; i++) {
                if (!isPassedAsPythonObject(arguments[i])) {
                    continue;
                }
                PooledValueCoercible wrapper = (PooledValueCoercible) arguments[i];
                if (!coerceAll) {
                    pythonArguments[i] = PythonCoercion.coercePooledValue(wrapper, context);
                }
                // the attributes of an object of another context (a pooled copy) are not the wrapper's
                if (wrapper instanceof ValueCoercible.GeneratedPropertyMembers members
                    && pythonArguments[i] instanceof Value pythonObject
                    && pythonObject.equals(wrapper.asPolyglotValue())) {
                    String[] names = members.micronautValueCoerciblePropertyNames();
                    if (names == null || names.length == 0) {
                        continue;
                    }
                    Value[] values = new Value[names.length];
                    for (int j = 0; j < names.length; j++) {
                        values[j] = pythonObject.getMember(names[j]);
                    }
                    writtenBack.add(new WrittenBack(members, pythonObject, names, values));
                }
            }
            return new PythonObjectArguments(context, pythonArguments, writtenBack);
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
            && !(argument instanceof ValueCoercible.GeneratedPropertyMembers members && members.micronautValueCoerciblePropertyNames() == null);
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
        Value result;
        try {
            result = call.get();
        } catch (RuntimeException | Error e) {
            syncWrappers();
            throw e;
        }
        return PythonContextRuntime.helper(context, SYNC_AFTER).execute(result, (ProxyExecutable) ignored -> {
            syncWrappers();
            return null;
        });
    }

    /**
     * Writes the attributes the Python method reassigned back to the fields of the wrappers it
     * received the objects of.
     */
    private void syncWrappers() {
        for (WrittenBack wrapper : writtenBack) {
            for (int j = 0; j < wrapper.names().length; j++) {
                Value after = wrapper.pythonObject().getMember(wrapper.names()[j]);
                if (after != null && !after.equals(wrapper.before()[j])) {
                    wrapper.members().micronautValueCoerciblePutMember(wrapper.names()[j], after);
                }
            }
        }
    }

    /**
     * A wrapper whose Python object a call receives, with the attributes it keeps in fields and
     * their values before the call.
     *
     * @param members The wrapper
     * @param pythonObject Its Python object, which the call receives
     * @param names The attributes the wrapper keeps in fields
     * @param before The values of the attributes before the call
     */
    private record WrittenBack(ValueCoercible.GeneratedPropertyMembers members, Value pythonObject, String[] names, @Nullable Value[] before) {
    }
}
