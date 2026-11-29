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
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.naming.NameUtils;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Members of Java objects that GraalPy host interop does not expose: the public methods a public
 * class inherits from a non-public superclass.
 * <p>
 * GraalPy only exposes a method whose declaring class is public, so the methods
 * {@code PullSubscribeOptions.Builder} inherits from the protected generic
 * {@code SubscribeOptions.Builder} are invisible ({@code foreign object has no attribute 'stream'})
 * although Java code calls them through the public subclass. The Python class registered for
 * {@code java.lang.Object} in {@link GraalPyContextFactory} asks {@link #inheritedMember} for such a
 * name after the regular lookup failed; the method is then invoked through a method handle looked
 * up on the public subclass, which is how compiled Java code reaches it.
 * </p>
 *
 * @author Micronaut Team
 * @since 5.2.0
 */
@Internal
public final class PythonHostMembers {

    // a ClassValue rather than a map keyed by class: the entry goes away with the class loader
    private static final ClassValue<Map<String, List<MethodHandle>>> INHERITED_METHODS = new ClassValue<>() {
        @Override
        protected Map<String, List<MethodHandle>> computeValue(Class<?> type) {
            return inheritedMethods(type);
        }
    };

    private static final ClassValue<Set<String>> INSTALLED_ACCESSOR_ALIASES = new ClassValue<>() {
        @Override
        protected Set<String> computeValue(Class<?> type) {
            return ConcurrentHashMap.newKeySet();
        }
    };
    private static final String[] ACCESSOR_PREFIXES = {"get", "is", "set"};
    private static final String HAND_OVER = "__micronaut_hand_over";
    private static final String PYTHON_LIST_OF = "__micronaut_python_list_of";

    private PythonHostMembers() {
    }

    /**
     * A callable invoking the public methods of the given name that the class of the receiver
     * inherits from a non-public superclass, or {@code null} when it has none.
     *
     * @param receiver The Java object
     * @param name The member name
     * @return The callable, or {@code null}
     */
    @UsedByGeneratedCode
    public static @Nullable Object inheritedMember(Object receiver, String name) {
        Map<String, List<MethodHandle>> methods = INHERITED_METHODS.get(receiver.getClass());
        List<MethodHandle> handles = methods.get(name);
        if (handles == null) {
            return null;
        }
        return (ProxyExecutable) arguments -> invoke(receiver, name, handles, arguments);
    }

    /**
     * The value Python is handed for an element of a Java list it indexes, as
     * {@link #pythonElements(Value, int)} hands over the elements it iterates.
     * <p>
     * Python calls it with a {@link Value}, which reaches Java without the target type mappings an
     * {@code Object} parameter runs: those probe a proxy through its members, each a call back into
     * Python, and cost more than the attribute reads the hand-over saves.
     *
     * @param value The element
     * @return The Python object of a wrapper, or the value itself
     */
    @UsedByGeneratedCode
    public static Value pythonObject(Value value) {
        return handOverOne(value.isProxyObject() ? value.asProxyObject() : value);
    }

    /**
     * The next elements of a Java iterator, at most {@code max}, as a new Python list of the context the
     * caller runs in: one call for a batch of the elements a Python loop iterates rather than one for each
     * attribute it reads. The element that is a generated wrapper is handed over as its Python object, so
     * that its attributes are read as plain Python attributes, rather than through the proxy of the wrapper.
     * A list shorter than {@code max} is the last one.
     * <p>
     * The object is associated with the wrapper, and its class reports the attributes Python writes on it
     * ({@link #written(Value, Value, Value)}), so that the Java code that holds the wrapper (the collection
     * a loop updates and saves) reads what Python wrote. An AOP proxy is handed over as it is, so that its
     * advice still applies.
     *
     * @param iterator The iterator, a Java {@link Iterator}
     * @param max The maximum number of elements
     * @return The Python list
     */
    @UsedByGeneratedCode
    public static Value pythonElements(Value iterator, int max) {
        Iterator<?> elements = (Iterator<?>) iterator.asHostObject();
        List<Object> batch = new ArrayList<>(Math.min(max, 64));
        while (batch.size() < max && elements.hasNext()) {
            batch.add(elements.next());
        }
        return handOver(batch.toArray());
    }

    /**
     * Reports an attribute that Python wrote on the Python object of a generated wrapper to the wrapper,
     * which keeps it in its Java field, and writes it to its own Python object when that is the object of
     * another context (a pooled context reads a copy).
     *
     * @param reference The back-reference the object keeps
     * @param name The attribute
     * @param value The value written
     */
    @UsedByGeneratedCode
    public static void written(Value reference, Value name, Value value) {
        Object owner = wrapper(reference);
        if (owner instanceof ValueCoercible.GeneratedPropertyMembers members) {
            members.micronautValueCoerciblePutMember(name.asString(), value);
            if (reference.asHostObject() instanceof HandedOverOwner handedOverOwner) {
                // the copy and its wrapper agree on this property again: a value Java sets on it later is told apart
                handedOverOwner.written(owner, name.asString());
            }
        }
    }

    /**
     * The content of a Java {@link Optional} Python reads ({@code get()}, {@code orElseThrow()}), handed
     * over as {@link #pythonElements(Value, int)} hands over the elements of a collection.
     *
     * @param optional The optional
     * @return The content
     */
    @UsedByGeneratedCode
    public static Value optionalElement(Value optional) {
        return handOverOne(((Optional<?>) optional.asHostObject()).orElseThrow());
    }

    /**
     * The content of a Java {@link Optional} Python reads with {@code orElse(other)}, handed over as
     * {@link #pythonElements(Value, int)} hands over the elements of a collection, or the other value.
     *
     * @param optional The optional
     * @param other The value of an empty optional
     * @return The content, or the other value
     */
    @UsedByGeneratedCode
    public static Value optionalElementOrElse(Value optional, Value other) {
        Optional<?> content = (Optional<?>) optional.asHostObject();
        return content.isPresent() ? handOverOne(content.get()) : other;
    }

    /**
     * The JavaBean accessor aliases of the wrapper of a handed-over object ({@code getX}, {@code isX},
     * {@code setX} for an attribute {@code x}) that Python installs on the class of the object, so that
     * code written against the wrapper ({@code point.getX()}, {@code point.setX(1)}) runs on the object.
     * <p>
     * They are installed as methods of the class rather than answered by a {@code __getattr__}: Truffle
     * interop sees a member only {@code __getattr__} answers as readable and also insertable, and rejects
     * that combination when Java asks the object whether it has the member.
     *
     * @param reference The back-reference the object keeps
     * @param names The attribute names of the object, a Python list
     * @return Triples of the alias, {@code get} or {@code set}, and the attribute
     */
    @UsedByGeneratedCode
    public static String[] accessorAliases(Value reference, Value names) {
        if (!(wrapper(reference) instanceof ValueCoercible.GeneratedPropertyMembers members)) {
            return new String[0];
        }
        Map<String, String[]> aliases = new LinkedHashMap<>();
        for (long i = 0; i < names.getArraySize(); i++) {
            String capitalized = NameUtils.capitalize(names.getArrayElement(i).asString());
            for (String prefix : ACCESSOR_PREFIXES) {
                String alias = prefix + capitalized;
                String getter = members.micronautValueCoercibleGetterPropertyName(alias);
                if (getter != null) {
                    aliases.putIfAbsent(alias, new String[] {alias, "get", getter});
                    continue;
                }
                String setter = members.micronautValueCoercibleSetterPropertyName(alias);
                if (setter != null) {
                    aliases.putIfAbsent(alias, new String[] {alias, "set", setter});
                }
            }
        }
        List<String> triples = new ArrayList<>(aliases.size() * 3);
        aliases.values().forEach(triple -> triples.addAll(List.of(triple)));
        return triples.toArray(new String[0]);
    }

    /**
     * Records the accessor aliases Python installed on the class of a handed-over object
     * ({@link #accessorAliases(Value, Value)}): the proxy of a wrapper of that class keeps resolving them
     * itself, through the wrapper, rather than calling the methods installed on its object.
     *
     * @param reference The back-reference the object keeps
     * @param aliases The installed aliases, a Python list
     */
    @UsedByGeneratedCode
    public static void accessorAliasesInstalled(Value reference, Value aliases) {
        Object owner = wrapper(reference);
        if (owner != null) {
            Set<String> installed = INSTALLED_ACCESSOR_ALIASES.get(owner.getClass());
            for (long i = 0; i < aliases.getArraySize(); i++) {
                installed.add(aliases.getArrayElement(i).asString());
            }
        }
    }

    /**
     * Whether Python installed the given accessor alias on the class of the objects of a wrapper class.
     *
     * @param wrapperClass The class of the wrapper
     * @param key The member name
     * @return {@code true} for an installed alias
     */
    static boolean isInstalledAccessorAlias(Class<?> wrapperClass, String key) {
        Set<String> installed = INSTALLED_ACCESSOR_ALIASES.get(wrapperClass);
        return !installed.isEmpty() && installed.contains(key);
    }

    /**
     * The wrapper a back-reference a handed-over object keeps refers to, or {@code null}.
     *
     * @param reference A {@link ValueCoercible.HostObjectReference} or a {@link HandedOverOwner}
     * @return The wrapper, or {@code null} when the reference is neither or its wrapper was collected
     */
    private static @Nullable Object wrapper(Value reference) {
        if (!reference.isHostObject()) {
            return null;
        }
        return switch (reference.asHostObject()) {
            case ValueCoercible.HostObjectReference(Object owner) -> owner;
            case HandedOverOwner owner -> owner.wrapper.get();
            default -> null;
        };
    }

    private static Value handOverOne(Object element) {
        return handOver(new Object[] {element}).getArrayElement(0);
    }

    private static Value handOver(Object[] elements) {
        Context context = Context.getCurrent();
        Object[] items = new Object[elements.length];
        int[] wrapperIndexes = new int[elements.length];
        int wrapperCount = 0;
        // a wrapper listed twice is handed over as one object
        PythonCoercion.HandedOver[] handed = new PythonCoercion.HandedOver[elements.length];
        Map<ValueCoercible, PythonCoercion.HandedOver> handedObjects = null;
        for (int i = 0; i < elements.length; i++) {
            Object element = elements[i];
            if (element instanceof ValueCoercible wrapper && !(element instanceof InterceptedProxy<?>)
                && !(element instanceof Enum<?>) && element instanceof ValueCoercible.GeneratedPropertyMembers) {
                if (handedObjects == null) {
                    handedObjects = new IdentityHashMap<>();
                }
                handed[i] = handedObjects.computeIfAbsent(wrapper, PythonCoercion::handedOverObject);
                items[i] = handed[i].object();
                wrapperIndexes[wrapperCount++] = i;
            } else {
                items[i] = element;
            }
        }
        if (wrapperCount == 0) {
            return PythonContextRuntime.helper(context, PYTHON_LIST_OF).execute(items);
        }
        // the elements enter Python with the call, followed by a triple for each object of a wrapper: its
        // index, the back-reference to the wrapper, which Python associates with an object that has none yet,
        // and the wrapper, which replaces an object that cannot keep it
        Object[] arguments = new Object[1 + items.length + wrapperCount * 3];
        arguments[0] = items.length;
        System.arraycopy(items, 0, arguments, 1, items.length);
        for (int i = 0; i < wrapperCount; i++) {
            Object wrapper = elements[wrapperIndexes[i]];
            int at = 1 + items.length + i * 3;
            arguments[at] = wrapperIndexes[i];
            arguments[at + 1] = handed[wrapperIndexes[i]].reference();
            arguments[at + 2] = wrapper;
        }
        return PythonContextRuntime.helper(context, HAND_OVER).execute(arguments);
    }

    private static Object invoke(Object receiver, String name, List<MethodHandle> handles, Value[] arguments) {
        MethodHandle selected = null;
        for (MethodHandle handle : handles) {
            MethodType type = handle.type();
            if (type.parameterCount() - 1 != arguments.length) {
                continue;
            }
            boolean matches = true;
            for (int i = 0; i < arguments.length && matches; i++) {
                matches = ValueCoercibles.matchesArgument(arguments[i], type.parameterType(i + 1))
                    || PythonConversion.unwrapHostObject(arguments[i], type.parameterType(i + 1)) != null;
            }
            if (matches) {
                selected = handle;
                break;
            }
        }
        if (selected == null) {
            selected = handles.stream()
                .filter(handle -> handle.type().parameterCount() - 1 == arguments.length)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No method [" + name + "] of [" + receiver.getClass().getName()
                    + "] accepts " + arguments.length + " argument(s)"));
        }
        MethodType type = selected.type();
        Object[] javaArguments = new Object[arguments.length + 1];
        javaArguments[0] = receiver;
        for (int i = 0; i < arguments.length; i++) {
            javaArguments[i + 1] = PythonConversion.convertValue(arguments[i], type.parameterType(i + 1));
        }
        try {
            return selected.invokeWithArguments(javaArguments);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("Invocation of [" + name + "] on [" + receiver.getClass().getName() + "] failed: " + e.getMessage(), e);
        }
    }

    /**
     * The public instance methods the nearest public class of a type inherits from non-public
     * superclasses, keyed by name, as method handles looked up on that public class.
     */
    private static Map<String, List<MethodHandle>> inheritedMethods(Class<?> type) {
        Map<String, List<MethodHandle>> methods = new ConcurrentHashMap<>();
        Class<?> publicType = type;
        while (publicType != null && !Modifier.isPublic(publicType.getModifiers())) {
            publicType = publicType.getSuperclass();
        }
        if (publicType == null || publicType == Object.class) {
            return methods;
        }
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        for (Method method : publicType.getMethods()) {
            Class<?> declaringClass = method.getDeclaringClass();
            if (Modifier.isStatic(method.getModifiers()) || Modifier.isPublic(declaringClass.getModifiers()) || method.isBridge()) {
                // GraalPy exposes the methods of public declaring classes itself
                continue;
            }
            try {
                MethodHandle handle = lookup.findVirtual(publicType, method.getName(), MethodType.methodType(method.getReturnType(), method.getParameterTypes()));
                methods.computeIfAbsent(method.getName(), name -> new ArrayList<>()).add(handle);
            } catch (NoSuchMethodException | IllegalAccessException e) {
                // not reachable through the public class: GraalPy's own error stands
            }
        }
        return methods;
    }

    /**
     * The back-reference a copy that a wrapper of another context was handed over as keeps to the
     * wrapper: weak, as the copy is kept for the context the wrapper is handed over in
     * ({@link PythonCoercion#handedOverObject(ValueCoercible)}). Once the wrapper is collected, the
     * writes of Python code that still holds the copy reach no wrapper, and Java code the copy is handed
     * to ({@code repository.update(book)}) wraps it anew.
     * <p>
     * It also holds the property values of the wrapper the copy agrees with, which a write Python makes
     * on the copy updates ({@link #written(Value, Value, Value)}).
     */
    public static final class HandedOverOwner {
        private final WeakReference<Object> wrapper;
        private final AtomicReference<Object @Nullable []> state;

        HandedOverOwner(Object wrapper, Object @Nullable [] state) {
            this.wrapper = new WeakReference<>(wrapper);
            this.state = new AtomicReference<>(state);
        }

        /**
         * The back-reference Java reads to find the wrapper of an object it is handed.
         *
         * @return The reference, or {@code null} once the wrapper was collected
         */
        public ValueCoercible.@Nullable HostObjectReference hostObjectReference() {
            Object owner = wrapper.get();
            return owner == null ? null : new ValueCoercible.HostObjectReference(owner);
        }

        Object @Nullable [] state() {
            return state.get();
        }

        /**
         * Records the value Python wrote on the copy, which the wrapper now holds as well, for that property
         * alone: a value Java set on another property since the copy was made still differs from the copy.
         */
        private void written(Object owner, String property) {
            state.updateAndGet(current -> current == null || !(owner instanceof ValueCoercible coercible)
                ? current
                : PythonCoercion.withProperty(coercible, current, property));
        }
    }
}
