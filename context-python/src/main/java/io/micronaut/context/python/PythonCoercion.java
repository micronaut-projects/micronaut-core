/*
 * Copyright 2017-2025 original authors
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
import io.micronaut.context.python.annotation.PythonClass;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.convert.ConversionService;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

/**
 * Coercion of Java values into a Python context: standard types, generated wrappers, pooled values and
 * the members they expose, including the adaptation of async Java members for Python callers.
 *
 * @since 5.2.0
 */
@Internal
public final class PythonCoercion {

    /** The declared types for which a plain JDK collection argument is copied with coerced elements. */
    private static final Set<Class<?>> COPIED_CONTAINER_TYPES = Set.of(List.class, Map.class, Set.class, Collection.class, Iterable.class);

    private static final String TRANSFERABLE_MEMBER_NAMES = "__micronaut_transferable_member_names";

    private static final String PUT_MEMBER = "__micronaut_put_member";

    private static final String PYTHON_LIST = "__micronaut_python_list";

    private static final String PYTHON_DICT = "__micronaut_python_dict";

    private static final String PYTHON_DICT_OF_DISTINCT_KEYS = "__micronaut_python_dict_of_distinct_keys";

    private static final String ASYNC_MEMBER_VALUE = "__micronaut_async_member_value";

    private static final String TO_PYTHON_STANDARD_TYPE = "__micronaut_to_python_standard_type";

    private static final String SCOPED_PROXY_FACTORY = "__micronaut_create_scoped_proxy";

    /** The Python class reference a generated type in the hierarchy of a class carries, if any; cached per class. */
    private static final ClassValue<Optional<PythonContextRuntime.PythonClassReference>> PYTHON_CLASS_REFERENCES = new ClassValue<>() {
        @Override
        protected Optional<PythonContextRuntime.PythonClassReference> computeValue(Class<?> type) {
            return Optional.ofNullable(findPythonClassReference(type));
        }
    };

    private static final AsyncMemberAdapter ASYNC_MEMBER_ADAPTER = new AsyncMemberAdapter();

    private static final ScopedValue<ContextConversion> CURRENT_CONTEXT_CONVERSION = ScopedValue.newInstance();
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final ClassValue<Optional<BeanIntrospection<Object>>> INTROSPECTIONS = new ClassValue<>() {
        @Override
        protected Optional<BeanIntrospection<Object>> computeValue(Class<?> type) {
            // the class loader of the generated class, which an application's shared introspector may not see
            ClassLoader classLoader = type.getClassLoader();
            BeanIntrospector introspector = classLoader == null ? BeanIntrospector.SHARED : BeanIntrospector.forClassLoader(classLoader);
            return (Optional) introspector.findIntrospection(type);
        }
    };

    private PythonCoercion() {
    }

    /**
     * Coerce a map whose keys or values may extend from {@link ValueCoercible} back to a native value map.
     * Keys are coerced like values, so a map keyed by generated Python wrappers reaches Python with its keys
     * as Python objects.
     * @param map The map
     * @param <K> The key type of the map
     * @param <V> The value type of the map
     * @return The resulting map
     */
    public static <K, V> @Nullable Map<Object, Object> coerceMap(@Nullable Map<K, V> map) {
        return coerceMap(map, null);
    }

    /**
     * Coerce a map whose keys or values may extend from {@link ValueCoercible} back to a native value map
     * for the given context: generated enum constants among the keys and values become the Python enum
     * members of that context, as a bare enum argument does.
     * @param map The map
     * @param context The target context, or {@code null} when the map is converted later with its context
     * @param <K> The key type of the map
     * @param <V> The value type of the map
     * @return The resulting map
     */
    @UsedByGeneratedCode
    public static <K, V> @Nullable Map<Object, Object> coerceMap(@Nullable Map<K, V> map, @Nullable Context context) {
        if (map == null) {
            return null;
        }
        Map<Object, Object> result = new LinkedHashMap<>(map.size());
        for (Map.Entry<K, V> entry : map.entrySet()) {
            result.put(coerceElement(entry.getKey(), context), coerceElement(entry.getValue(), context));
        }
        return result;
    }

    /**
     * Coerce a collection element: a generated wrapper becomes its Python value; a pooled wrapper stays the
     * host bridge Python reads through its generated accessors, except a generated enum constant, which is
     * the Python enum member of the target context when that is known.
     */
    private static @Nullable Object coerceElement(@Nullable Object element, @Nullable Context context) {
        Object coerced = coerceValue(element);
        if (coerced instanceof PooledValueCoercible pooledValueCoercible) {
            return context != null && element instanceof Enum<?> ? coercePooledValue(pooledValueCoercible, context) : element;
        }
        return coerced;
    }

    /**
     * Coerce a list of types that may extend from {@link ValueCoercible} back to a native value list.
     * @param list The list
     * @param <E> The element type of the list
     * @return The resulting list
     *
     */
    public static <E> @Nullable List<Object> coerceList(@Nullable List<E> list) {
        return coerceList(list, null);
    }

    /**
     * Coerce a list of types that may extend from {@link ValueCoercible} back to a native value list for the
     * given context: generated enum constants become the Python enum members of that context.
     * @param list The list
     * @param context The target context, or {@code null} when the list is converted later with its context
     * @param <E> The element type of the list
     * @return The resulting list
     */
    @UsedByGeneratedCode
    public static <E> @Nullable List<Object> coerceList(@Nullable List<E> list, @Nullable Context context) {
        if (list == null) {
            return null;
        }
        List<@Nullable Object> result = new ArrayList<>(list.size());
        for (E element : list) {
            result.add(coerceElement(element, context));
        }
        return result;
    }

    /**
     * Coerce a generated Python-backed Java wrapper back to its native Python value.
     * @param value The value
     * @return The native Python value when available
     */
    @UsedByGeneratedCode
    public static @Nullable Object coerceValue(@Nullable Object value) {
        return switch (value) {
            case ValueCoercible valueCoercible when !(value instanceof PooledValueCoercible) ->
                valueCoercible.asPolyglotValue();
            case InterceptedProxy<?> proxy when isPythonInterfaceProxy(proxy) -> interceptedTargetValue(proxy);
            case null, default -> value;
        };
    }

    /**
     * Coerce values passed into a target Python context.
     *
     * @param value The value to coerce
     * @param context The target context
     * @return The coerced value
     */
    public static @Nullable Object coerceToContext(@Nullable Object value, Context context) {
        if (isInteropPrimitive(value)) {
            return value;
        }
        return withContextConversion(context, () -> coerceToContext0(value, context));
    }

    private static @Nullable Object coerceNestedToContext(@Nullable Object value, Context context) {
        return isInteropPrimitive(value) ? value : coerceToContext0(value, context);
    }

    private static @Nullable Object coerceToContext0(@Nullable Object value, Context context) {
        Object standardType = coerceStandardTypeToContext(value, context);
        if (standardType != value) {
            return standardType;
        }
        if (value != null && value.getClass().isArray()) {
            if (value instanceof byte[]) {
                // a byte[] payload is already an interop array; keeping it lets Python pass it on to
                // Java byte[] parameters and overloads unchanged
                return value;
            }
            // one copy per array within a conversion: an array passed as two arguments, or nested twice, reaches
            // Python as one object, as it is one object in Java, so a write through either is seen through both
            ContextConversion conversion = CURRENT_CONTEXT_CONVERSION.isBound() ? CURRENT_CONTEXT_CONVERSION.get() : null;
            @Nullable Object[] copied = conversion == null ? null : conversion.copyOf(value);
            if (copied != null) {
                return copied;
            }
            int length = Array.getLength(value);
            @Nullable Object[] result = new @Nullable Object[length];
            if (conversion != null) {
                conversion.rememberCopy(value, result);
            }
            for (int i = 0; i < length; i++) {
                result[i] = coerceNestedToContext(Array.get(value, i), context);
            }
            return result;
        }
        switch (value) {
            case null -> {
                return null;
            }
            case PooledValueCoercible pooledValueCoercible -> {
                return coercePooledValue(pooledValueCoercible, context);
            }
            case ValueCoercible valueCoercible -> {
                Value polyglotValue = valueCoercible.asPolyglotValue();
                if (isValueInContext(polyglotValue, context)) {
                    return polyglotValue;
                }
                throw new IllegalArgumentException(
                    "Python wrapper " + value.getClass().getName() + " cannot be reconstructed in the target context"
                );
            }
            case Value polyglotValue -> {
                if (isValueInContext(polyglotValue, context)) {
                    return polyglotValue;
                }
                throw new IllegalArgumentException("Cannot pass a polyglot Value to a different context");
            }
            case InterceptedProxy<?> proxy when isPythonInterfaceProxy(proxy) -> {
                return interceptedTargetValue(proxy, context);
            }
            case List<?> list -> {
                return coerceCollectionToContext(list, context);
            }
            case Map<?, ?> map -> {
                return coerceCollectionToContext(map, context);
            }
            case Set<?> set -> {
                return coerceCollectionToContext(set, context);
            }
            default -> {
            }
        }
        return value;
    }

    /**
     * Coerces a Java collection for a Python context.
     *
     * <p>A view of a Python collection ({@link PythonCollectionView}, or the Java view GraalPy returns
     * from {@link Value#as(Class)}) of the target context is the Python collection itself, and a
     * {@link PythonCollectionView} of another context is copied into a native collection. A plain JDK
     * collection (a {@code java.util} implementation such as {@link ArrayList} or {@link HashMap},
     * including the unmodifiable ones) is copied with coerced elements, so Python receives a mutable
     * collection of Python objects and never mutates Java state it was merely handed. A collection of
     * any other class, for example a cache or a view that implements {@link Map}, is passed by
     * reference: it keeps its identity and its API, and is never iterated or copied.</p>
     */
    private static @Nullable Object coerceCollectionToContext(Object collection, Context context) {
        if (collection instanceof PythonCollectionView view) {
            // a Python-owned collection stays a native Python collection in another context as well
            return view.isIn(context) ? view.pythonValue() : pythonCollectionElement(view, context);
        }
        if (isGuestBackedCollection(collection)) {
            Value guest = Value.asValue(collection);
            if (isValueInContext(guest, context)) {
                // a view of a Python collection of this context: hand the collection itself back
                return guest;
            }
            return copyCollection(collection, context);
        }
        return isPlainCollection(collection) ? copyCollection(collection, context) : collection;
    }

    /**
     * Copies a plain Java collection with coerced elements. A list or map holding Python objects
     * (Python beans injected at a Java interface they implement, for example) is copied into a native
     * Python list or dict: Python sees a collection of its own objects, and Java code Python hands it
     * to views it at the element type it declares, so each element is converted back to its generated
     * Java class. A Java list of the polyglot values would reach that code as it is, and fail with a
     * {@link ClassCastException} on the first element. A map whose keys a Python dict cannot hold as
     * they are (an unhashable key, or keys distinct in Java but equal in Python, such as Integer 1 and
     * Long 1) stays a Java map. The copy holds exactly the elements or entries its iterator visits,
     * collected as they are visited: a concurrent collection that changes size meanwhile cannot leave
     * the copy short or padded with nulls, though a weakly consistent iterator, such as that of a
     * {@code ConcurrentHashMap}, may or may not reflect updates made during the copy.
     */
    private static Object copyCollection(Object collection, Context context) {
        return switch (collection) {
            case List<?> list -> {
                List<@Nullable Object> items = new ArrayList<>(list.size());
                boolean pythonElements = false;
                for (Object element : list) {
                    Object coerced = coerceNestedToContext(element, context);
                    pythonElements |= isGuestValue(coerced);
                    items.add(coerced);
                }
                if (pythonElements) {
                    yield PythonContextRuntime.helper(context, PYTHON_LIST).execute((Object) items.toArray());
                }
                yield items;
            }
            case Map<?, ?> map -> {
                List<@Nullable Object> keys = new ArrayList<>(map.size());
                List<@Nullable Object> values = new ArrayList<>(map.size());
                boolean pythonElements = false;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    Object key = coerceNestedToContext(entry.getKey(), context);
                    Object value = coerceNestedToContext(entry.getValue(), context);
                    pythonElements |= isGuestValue(key) || isGuestValue(value);
                    keys.add(key);
                    values.add(value);
                }
                if (pythonElements) {
                    Value dict = PythonContextRuntime.helper(context, PYTHON_DICT_OF_DISTINCT_KEYS).execute(keys.toArray(), values.toArray());
                    if (!dict.isNull()) {
                        yield dict;
                    }
                }
                Map<@Nullable Object, @Nullable Object> result = new LinkedHashMap<>(keys.size());
                for (int i = 0; i < keys.size(); i++) {
                    result.put(keys.get(i), values.get(i));
                }
                yield result;
            }
            case Set<?> set -> {
                Set<@Nullable Object> result = new HashSet<>();
                for (Object element : set) {
                    result.add(coerceNestedToContext(element, context));
                }
                yield result;
            }
            default -> collection;
        };
    }

    /**
     * Whether a coerced element is a Python object, rather than a Java object or a primitive.
     */
    private static boolean isGuestValue(@Nullable Object coerced) {
        return coerced instanceof Value value && !value.isHostObject();
    }

    private static boolean isPlainCollection(Object collection) {
        return collection.getClass().getName().startsWith("java.util.");
    }

    /**
     * The Java view of a {@code list} attribute of a Python object, for the generated field of the
     * property: the Python list stays the attribute and the source of truth, reads and writes through
     * the returned list reach it. A Java list assigned to the attribute is returned as it is, and an
     * iterable that is not a list is converted the way {@link PythonConversion#convertList} does.
     *
     * @param member The attribute value
     * @param elementType The declared element type
     * @param <E> The element type
     * @return The list, or {@code null} for {@code None}
     */
    @UsedByGeneratedCode
    @SuppressWarnings("unchecked")
    public static <E> @Nullable List<E> listView(Value member, Class<E> elementType) {
        if (PythonConversion.isNone(member)) {
            return null;
        }
        if (member.isHostObject() && member.asHostObject() instanceof List<?> list) {
            return (List<E>) list;
        }
        if (member.hasArrayElements()) {
            return new PythonListView<>(member, elementType);
        }
        return PythonConversion.convertList(member, elementType);
    }

    /**
     * The Java view of a {@code dict} attribute of a Python object, for the generated field of the
     * property, as {@link #listView} for a list.
     *
     * @param member The attribute value
     * @param keyType The declared key type
     * @param valueType The declared value type
     * @param <K> The key type
     * @param <V> The value type
     * @return The map, or {@code null} for {@code None}
     */
    @UsedByGeneratedCode
    @SuppressWarnings("unchecked")
    public static <K, V> @Nullable Map<K, V> mapView(Value member, Class<K> keyType, Class<V> valueType) {
        if (PythonConversion.isNone(member)) {
            return null;
        }
        if (member.isHostObject() && member.asHostObject() instanceof Map<?, ?> map) {
            return (Map<K, V>) map;
        }
        if (member.hasHashEntries()) {
            return new PythonMapView<>(member, keyType, valueType);
        }
        return PythonConversion.convertMap(member, keyType, valueType);
    }

    /**
     * Writes the list held by the generated field of a property to the attribute of the Python object
     * and returns the field value to hold from then on. A view of the attribute of this context is
     * already current. Any other Java list is copied into a new Python list, so the attribute keeps
     * its native type, and the view of that list becomes the field value: the collection assigned
     * from Java is detached from that point. A collection class of its own (not a JDK one) is passed
     * by reference, as an argument would be.
     *
     * @param target The Python object
     * @param name The attribute name
     * @param value The field value
     * @param elementType The declared element type
     * @return The list to keep in the field
     */
    @UsedByGeneratedCode
    public static @Nullable List<?> putListMember(Value target, String name, @Nullable List<?> value, Class<?> elementType) {
        Context context = target.getContext();
        if (value == null || isAssignedAsIs(value, context)) {
            putMember(target, name, value);
            return value;
        }
        memberSetter(context).executeVoid(target, name, pythonList(value, context));
        return listView(target.getMember(name), elementType);
    }

    /**
     * Writes the map held by the generated field of a property to the attribute of the Python object
     * and returns the field value to hold from then on, as {@link #putListMember} for a list.
     *
     * @param target The Python object
     * @param name The attribute name
     * @param value The field value
     * @param keyType The declared key type
     * @param valueType The declared value type
     * @return The map to keep in the field
     */
    @UsedByGeneratedCode
    public static @Nullable Map<?, ?> putMapMember(Value target, String name, @Nullable Map<?, ?> value, Class<?> keyType, Class<?> valueType) {
        Context context = target.getContext();
        if (value == null || isAssignedAsIs(value, context)) {
            putMember(target, name, value);
            return value;
        }
        memberSetter(context).executeVoid(target, name, pythonDict(value, context));
        return mapView(target.getMember(name), keyType, valueType);
    }

    /**
     * Whether a field value is assigned to the Python attribute as it is: a view of a collection of
     * the target context, or a collection class of its own that is passed by reference. A plain JDK
     * collection, or a view of another context, is copied into a native Python collection.
     */
    private static boolean isAssignedAsIs(Object value, Context context) {
        if (value instanceof PythonCollectionView view) {
            return view.isIn(context);
        }
        return !isPlainCollection(value);
    }

    /**
     * Converts an element of a Python collection read through a view: a nested Python list or dict
     * requested as a plain {@link List} or {@link Map} is viewed in turn, so nested collections keep
     * the same semantics; every other element is converted to the declared type.
     */
    @SuppressWarnings("unchecked")
    static <T> @Nullable T viewElement(Value element, Class<T> targetType) {
        if (!element.isHostObject() && !element.isString()) {
            if (targetType == List.class && element.hasArrayElements()) {
                return (T) new PythonListView<>(element, Object.class);
            }
            if (targetType == Map.class && element.hasHashEntries()) {
                return (T) new PythonMapView<>(element, Object.class, Object.class);
            }
        }
        return PythonConversion.convertValue(element, targetType);
    }

    /**
     * A new Python list with the coerced elements of a Java list; nested plain lists and maps become
     * Python lists and dicts as well.
     */
    private static Value pythonList(List<?> list, Context context) {
        Object[] items = new Object[list.size()];
        int i = 0;
        for (Object element : list) {
            items[i++] = pythonCollectionElement(element, context);
        }
        return PythonContextRuntime.helper(context, PYTHON_LIST).execute((Object) items);
    }

    private static Value pythonDict(Map<?, ?> map, Context context) {
        Object[] keys = new Object[map.size()];
        Object[] values = new Object[map.size()];
        int i = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            keys[i] = pythonCollectionElement(entry.getKey(), context);
            values[i++] = pythonCollectionElement(entry.getValue(), context);
        }
        return PythonContextRuntime.helper(context, PYTHON_DICT).execute(keys, values);
    }

    /**
     * Coerces a value written through a view into a Python collection: a plain Java list or map
     * becomes a Python list or dict, so the Python collection holds Python values only.
     *
     * @param value The value
     * @param context The context of the Python collection
     * @return The coerced value
     */
    static @Nullable Object viewValue(@Nullable Object value, Context context) {
        if (isInteropPrimitive(value)) {
            return value;
        }
        return withNullableContextConversion(context, () -> pythonCollectionElement(value, context));
    }

    private static @Nullable Object pythonCollectionElement(@Nullable Object element, Context context) {
        if (element instanceof List<?> list && (isPlainCollection(list) || list instanceof PythonCollectionView)) {
            return pythonList(list, context);
        }
        if (element instanceof Map<?, ?> map && (isPlainCollection(map) || map instanceof PythonCollectionView)) {
            return pythonDict(map, context);
        }
        return coerceNestedToContext(element, context);
    }

    /**
     * Whether a collection is the Java view of a Python collection, as returned by
     * {@link Value#as(Class)} for {@link List}, {@link Map} and {@link Set} targets.
     */
    private static boolean isGuestBackedCollection(Object collection) {
        return collection.getClass().getName().startsWith("com.oracle.truffle.polyglot.");
    }

    /**
     * Coerce a value using the generated Java bridge's declared parameter type.
     * A collection argument is only rebuilt with coerced elements when the Python
     * method declares the plain collection contract; a parameter declared with a
     * more specific type (a cache, a view) always stays the host object it is.
     *
     * @param value The value to coerce
     * @param context The target context
     * @param declaredType The declared Java bridge parameter type
     * @return The coerced value
     */
    public static @Nullable Object coerceToContext(@Nullable Object value, Context context, Class<?> declaredType) {
        if (isInteropPrimitive(value)) {
            return value;
        }
        return withContextConversion(context, () -> coerceToContext0(value, context, declaredType));
    }

    private static @Nullable Object coerceToContext0(@Nullable Object value, Context context, Class<?> declaredType) {
        if (value == null) {
            return null;
        }
        if (declaredType == null) {
            return coerceToContext0(value, context);
        }
        Object standardType = coerceStandardTypeToContext(value, context);
        if (standardType != value) {
            return standardType;
        }
        if (declaredType.isArray() && value.getClass().isArray()) {
            return coerceToContext0(value, context);
        }
        return switch (value) {
            case PooledValueCoercible pooledValueCoercible ->
                coercePooledValue(pooledValueCoercible, context);
            case ValueCoercible _, Value _ -> coerceToContext0(value, context);
            case InterceptedProxy<?> proxy when isPythonInterfaceProxy(proxy) -> interceptedTargetValue(proxy, context);
            case List<?> _ when List.class.equals(declaredType) ->
                coerceToContext0(value, context);
            case Map<?, ?> _ when Map.class.equals(declaredType) ->
                coerceToContext0(value, context);
            case Set<?> _ when Set.class.equals(declaredType) ->
                coerceToContext0(value, context);
            // a parameter declared as a Collection or an Iterable receives Python objects, as a List one does,
            // and a plain JDK collection of another kind (an ArrayDeque, say) a list of them
            case Collection<?> collection when Collection.class.equals(declaredType) || Iterable.class.equals(declaredType) ->
                collection instanceof List<?> || collection instanceof Set<?> || !isPlainCollection(collection)
                    ? coerceToContext0(value, context)
                    : copyCollection(new ArrayList<>(collection), context);
            default -> value;
        };
    }

    /**
     * Coerce a value an interceptor chain of an advised Python method hands to Python: an argument an
     * interceptor replaced, or the result of the chain.
     * <p>
     * The value is converted as a bridge argument is, so the Python code receives Python values (a
     * {@code date}, a {@code Decimal}, the object of a generated wrapper) rather than Java objects, and a
     * {@code null} is the {@code None} of the context rather than a foreign null. A generated wrapper of
     * a bean of another context (an object of one context that a Java introduction returns to a pooled
     * caller, say) cannot be reconstructed there and stays the host wrapper, whose calls return to the
     * context that owns it.
     *
     * @param value The value
     * @param context The context of the Python code receiving it
     * @param declaredType The declared Java type, or {@code null} to convert by the value alone
     * @return The value to hand to Python
     */
    public static Object coerceAdvisedValue(@Nullable Object value, Context context, @Nullable Class<?> declaredType) {
        if (value == null) {
            return PythonContextRuntime.none(context);
        }
        if (isForeignWrapper(value, context)) {
            return value;
        }
        Object coerced;
        if ((declaredType == null || declaredType.isArray() || COPIED_CONTAINER_TYPES.contains(declaredType))
            && holdsForeignWrapper(value, context)) {
            // copied as a bridge argument is, keeping the wrappers that cannot be reconstructed here
            coerced = withContextConversion(context, () -> copyKeepingForeignWrappers(value, context));
        } else {
            coerced = declaredType == null ? coerceToContext(value, context) : coerceToContext(value, context, declaredType);
        }
        return coerced == null ? PythonContextRuntime.none(context) : coerced;
    }

    private static boolean isForeignWrapper(Object value, Context context) {
        return value instanceof ValueCoercible coercible
            && !(value instanceof PooledValueCoercible)
            && !isValueInContext(coercible.asPolyglotValue(), context);
    }

    /**
     * Whether a plain JDK collection, map or object array holds, at any depth, the generated wrapper of an
     * object of another context, which {@link #coerceToContext(Object, Context)} refuses to reconstruct.
     */
    private static boolean holdsForeignWrapper(@Nullable Object value, Context context) {
        return switch (value) {
            case Object[] array -> {
                for (Object element : array) {
                    if (isForeignWrapper(element, context) || holdsForeignWrapper(element, context)) {
                        yield true;
                    }
                }
                yield false;
            }
            case Map<?, ?> map when isPlainCollection(map) -> holdsForeignWrapper(map.keySet().toArray(), context)
                || holdsForeignWrapper(map.values().toArray(), context);
            case Collection<?> collection when isPlainCollection(collection) -> holdsForeignWrapper(collection.toArray(), context);
            case null, default -> false;
        };
    }

    private static @Nullable Object coerceAdvisedElement(@Nullable Object value, Context context) {
        if (value == null || isForeignWrapper(value, context)) {
            return value;
        }
        return holdsForeignWrapper(value, context) ? copyKeepingForeignWrappers(value, context) : coerceToContext(value, context);
    }

    /**
     * A copy of a plain JDK collection, map or object array that {@link #holdsForeignWrapper} holds such a
     * wrapper, with its other elements coerced as {@link #coerceToContext(Object, Context)} coerces them.
     */
    private static Object copyKeepingForeignWrappers(Object value, Context context) {
        return switch (value) {
            case Object[] array -> {
                @Nullable Object[] result = new Object[array.length];
                for (int i = 0; i < array.length; i++) {
                    result[i] = coerceAdvisedElement(array[i], context);
                }
                yield result;
            }
            case Map<?, ?> map -> {
                Map<@Nullable Object, @Nullable Object> result = new LinkedHashMap<>(map.size());
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    result.put(coerceAdvisedElement(entry.getKey(), context), coerceAdvisedElement(entry.getValue(), context));
                }
                yield result;
            }
            case Set<?> set -> {
                Set<@Nullable Object> result = new HashSet<>();
                for (Object element : set) {
                    result.add(coerceAdvisedElement(element, context));
                }
                yield result;
            }
            case Collection<?> collection -> {
                List<@Nullable Object> result = new ArrayList<>(collection.size());
                for (Object element : collection) {
                    result.add(coerceAdvisedElement(element, context));
                }
                yield result;
            }
            default -> value;
        };
    }

    /**
     * Determines whether a polyglot value belongs to the supplied context.
     *
     * @param value The value to inspect
     * @param context The expected context
     * @return Whether the value belongs to the context
     */
    @UsedByGeneratedCode
    public static boolean isValueInContext(@Nullable Value value, Context context) {
        return value != null && context.equals(value.getContext());
    }

    /**
     * The Python object the Python view of a generated wrapper reads
     * ({@link ValueCoercible#PYTHON_OBJECT_MEMBER}).
     * <p>
     * A wrapper that Java created rather than read from Python ({@code ObjectMapper.readValue(json,
     * PyDataclass)}, {@code client.retrieve(request, PyDataclass)}, a bean introspection) creates its
     * Python object in the primary context of the application whose runtime is installed. While a
     * nested {@code ApplicationContext.run(...)} is the installed one, that is not the context the
     * calling Python code runs in, and the object reached it as a foreign object: the view reported
     * the class of, compared and printed that foreign object instead of the Python one, so
     * {@code isinstance}, {@code ==} and {@code repr} all failed.
     * <p>
     * A reconstructible wrapper is therefore reconstructed in the entered context, once: the
     * reconstruction is kept in the state of that context, keyed by the object the wrapper holds, so
     * the view answers with the same object every time and a type with identity semantics compares
     * equal to itself, hashes stably and can be a dictionary key. It is the state of the wrapper at
     * that moment; the members of the wrapper itself are not affected and still read and write the
     * wrapper's own object, which is what {@code asPolyglotValue()} keeps handing to Python code that
     * calls it. A wrapper whose object already belongs to the entered context, which is every wrapper
     * of an application that runs alone, is returned unchanged.
     *
     * @param coercible The generated wrapper
     * @return The Python object of the entered context, or the wrapper's own when there is no other
     */
    static Value pythonObjectInCurrentContext(ValueCoercible coercible) {
        Value value = coercible.asPolyglotValue();
        if (!(coercible instanceof PooledValueCoercible pooled)) {
            return value;
        }
        Context current = enteredContext();
        if (current == null || isValueInContext(value, current)) {
            return value;
        }
        Map<Value, Value> viewedValues = PythonContextRegistry.state(current).viewedValues;
        Value viewed = viewedValues.get(value);
        if (viewed == null) {
            viewed = coercePooledValue(pooled, current);
            // a concurrent view of the same object wins, so every caller sees one object
            Value raced = viewedValues.putIfAbsent(value, viewed);
            if (raced != null) {
                viewed = raced;
            }
        }
        return viewed;
    }

    /**
     * The Python object a wrapper is handed over as ({@link PythonHostMembers}), and the back-reference
     * the object keeps to the wrapper.
     * <p>
     * The back-reference is weak ({@link PythonHostMembers.HandedOverOwner}): the context keeps it outside
     * the object, and a strong one would keep the wrapper, and the object it holds, reachable for the
     * lifetime of the context. The wrapper's own object is handed over when it belongs to the entered
     * context. A wrapper of another context is handed over as a copy reconstructed in the entered context. The copy is kept, so that a
     * loop over the same collection reads the same objects, while the property values of the wrapper are
     * those it was made from ({@link #wrapperState(ValueCoercible)}), and Python wrote nothing on it: a value
     * Java set on the wrapper since is read from a new copy.
     *
     * @param coercible The generated wrapper
     * @return The Python object of the entered context and its back-reference
     */
    static HandedOver handedOverObject(ValueCoercible coercible) {
        return handedOverObject(coercible, enteredContext());
    }

    /**
     * The Python object a wrapper is handed over as in the given context; see
     * {@link #handedOverObject(ValueCoercible)}.
     *
     * @param coercible The generated wrapper
     * @param current The context the object is handed to, or {@code null} for the wrapper's own object
     * @return The Python object of the context and its back-reference
     */
    static HandedOver handedOverObject(ValueCoercible coercible, @Nullable Context current) {
        Value value = coercible.asPolyglotValue();
        if (!(coercible instanceof PooledValueCoercible pooled) || current == null || isValueInContext(value, current)) {
            return new HandedOver(value, new PythonHostMembers.HandedOverOwner(coercible, null));
        }
        @Nullable Object @Nullable [] state = wrapperState(coercible);
        Map<Value, HandedOverCopy> copies = PythonContextRegistry.state(current).handedOverCopies;
        if (state != null) {
            HandedOverCopy cached = copies.get(value);
            if (cached != null && Arrays.equals(cached.owner().state(), state)) {
                return new HandedOver(cached.copy(), cached.owner());
            }
        }
        PythonHostMembers.HandedOverOwner owner = new PythonHostMembers.HandedOverOwner(coercible, state);
        HandedOverCopy copy = new HandedOverCopy(coercePooledValue(pooled, current), owner);
        if (state != null) {
            copies.put(value, copy);
        } else {
            copies.remove(value);
        }
        return new HandedOver(copy.copy(), owner);
    }

    /**
     * The property values of a wrapper a kept copy is compared with, or {@code null} when its copies are
     * not kept: a wrapper without a bean introspection, or one with a property value that can change
     * without being replaced (a collection, a map, a nested object), which its copy holds a copy of.
     * <p>
     * The values are immutable (numbers, strings, booleans, enum constants, {@code null}), so they are
     * compared by equality, as a primitive property boxes a new object for each read, and holding them
     * keeps nothing else reachable.
     *
     * @param coercible The wrapper
     * @return The values, or {@code null}
     */
    static @Nullable Object @Nullable [] wrapperState(ValueCoercible coercible) {
        BeanIntrospection<Object> introspection = INTROSPECTIONS.get(coercible.getClass()).orElse(null);
        if (introspection == null) {
            return null;
        }
        Collection<BeanProperty<Object, Object>> properties = introspection.getBeanProperties();
        @Nullable Object[] state = new Object[properties.size()];
        int i = 0;
        for (BeanProperty<Object, Object> property : properties) {
            Object propertyValue = property.isWriteOnly() ? null : property.get(coercible);
            if (propertyValue != null && !isImmutableValue(propertyValue)) {
                return null;
            }
            state[i++] = propertyValue;
        }
        return state;
    }

    private static boolean isImmutableValue(Object value) {
        return value instanceof String
            || value instanceof Integer || value instanceof Long || value instanceof Double || value instanceof Float
            || value instanceof Short || value instanceof Byte || value instanceof BigDecimal || value instanceof BigInteger
            || value instanceof Boolean || value instanceof Character || value instanceof Enum<?> || value instanceof UUID
            || value instanceof LocalDate || value instanceof LocalTime || value instanceof LocalDateTime
            || value instanceof OffsetDateTime || value instanceof ZonedDateTime || value instanceof Instant
            || value instanceof Duration || value instanceof Period || value instanceof ZoneId;
    }

    /**
     * A member of the Python object of a generated wrapper as the caller reads it: a standard library
     * value of the object ({@code uuid.UUID}, {@code decimal.Decimal}, a {@code datetime}, ...) read by
     * Python code of another context is materialised again in the context of the caller.
     * <p>
     * A wrapper keeps the object of the context it created it in, the primary context for an entity
     * that Java created (a repository result, a joined association). Python code of a pooled context
     * that reads an attribute of the wrapper through its proxy would otherwise get the value of that
     * other context, which it sees as a {@code ForeignObject}: its {@code str()} is the {@code repr} of
     * the Python value ({@code UUID('...')}) and it compares equal to no value of its own context, so
     * the same attribute read the same way differed with the context the wrapper was created in.
     * Wrappers and other host objects are not copied (they cross contexts by reference), nor are the
     * objects and callables of the wrapper's own context, which keep their identity.
     *
     * @param member The member read from the Python object of a wrapper
     * @return The member of the context the caller runs in, or the member itself
     */
    static Object memberInEnteredContext(Value member) {
        Context current = enteredContext();
        // checked first: it is host-side, while each type test below is an interop call
        if (current == null || isValueInContext(member, current)) {
            return member;
        }
        if (member.isHostObject() || member.isString() || member.isNumber() || member.isBoolean()) {
            return member;
        }
        Object standardValue = GraalPyHostAccessFactory.standardLibraryValue(member);
        if (standardValue != null) {
            Object converted = coerceStandardTypeToContext(standardValue, current);
            return converted != null ? converted : member;
        }
        Value enumMember = PythonContextRuntime.enumMemberInContext(member, current);
        return enumMember != null ? enumMember : member;
    }

    /**
     * The value a proxy member answers for a Python {@code None}: the {@code None} of the context the
     * caller runs in, which Python reads as its own {@code None}, where a Java {@code null} surfaced as a
     * {@code ForeignNone} ({@code type(x)} was not {@code NoneType}).
     *
     * @return The {@code None} of the entered context, or {@code null} when the caller is plain Java
     */
    static @Nullable Object noneInEnteredContext() {
        Context current = enteredContext();
        return current == null ? null : PythonContextRuntime.none(current);
    }

    /**
     * The polyglot context the calling thread is executing in.
     *
     * @return The entered context, or {@code null} when the caller is plain Java
     */
    private static @Nullable Context enteredContext() {
        try {
            return Context.getCurrent();
        } catch (IllegalStateException e) {
            return null;
        }
    }

    /**
     * Converts a generated wrapper while preserving wrapper identity for the current conversion.
     *
     * @param value The generated wrapper
     * @param context The target context
     * @return The context-local Python value
     */
    @UsedByGeneratedCode
    public static Value coercePooledValue(PooledValueCoercible value, Context context) {
        return withContextConversion(context, () -> {
            ContextConversion conversion = CURRENT_CONTEXT_CONVERSION.get();
            Value existing = conversion.get(value);
            if (existing != null) {
                return existing;
            }
            if (!conversion.begin(value)) {
                throw new IllegalStateException(
                    "Cyclic Python wrapper cannot be reconstructed before its target instance is allocated: "
                        + value.getClass().getName()
                );
            }
            try {
                Value reconstructed = value.reconstructPolyglotValue(context);
                conversion.remember(value, reconstructed);
                return reconstructed;
            } finally {
                conversion.end(value);
            }
        });
    }

    /**
     * Registers a newly allocated Python object before generated code populates its properties.
     *
     * @param source The source wrapper
     * @param context The target context
     * @param value The newly allocated value
     */
    @UsedByGeneratedCode
    public static void rememberPooledValue(PooledValueCoercible source, Context context, Value value) {
        if (!CURRENT_CONTEXT_CONVERSION.isBound()
            || !CURRENT_CONTEXT_CONVERSION.get().context.equals(context)
            || !value.getContext().equals(context)) {
            throw new IllegalStateException("No matching Python context conversion is active");
        }
        CURRENT_CONTEXT_CONVERSION.get().remember(source, value);
    }

    /**
     * Runs an operation within one conversion scope for a context, so that a wrapper converted more
     * than once by it (the same object passed as two arguments, say) becomes one Python object.
     *
     * @param context The target context
     * @param operation The operation
     * @param <T> The result type
     * @return The result of the operation
     */
    static <T> T withConversionScope(Context context, Supplier<T> operation) {
        return withContextConversion(context, operation);
    }

    private static <T> T withContextConversion(Context context, Supplier<T> operation) {
        if (CURRENT_CONTEXT_CONVERSION.isBound() && CURRENT_CONTEXT_CONVERSION.get().context.equals(context)) {
            return operation.get();
        }
        return ScopedValue.where(CURRENT_CONTEXT_CONVERSION, new ContextConversion(context)).call(operation::get);
    }

    private static @Nullable Object withNullableContextConversion(Context context, Supplier<@Nullable Object> operation) {
        if (CURRENT_CONTEXT_CONVERSION.isBound() && CURRENT_CONTEXT_CONVERSION.get().context.equals(context)) {
            return operation.get();
        }
        return ScopedValue.where(CURRENT_CONTEXT_CONVERSION, new ContextConversion(context)).call(operation::get);
    }

    private static @Nullable Object coerceStandardTypeToContext(@Nullable Object value, Context context) {
        return switch (value) {
            case null -> null;
            case BigDecimal decimal -> standardTypeHelper(context).execute("decimal", decimal.toString());
            case LocalDate localDate ->
                standardTypeHelper(context).execute("date", localDate.toString());
            case LocalTime localTime ->
                standardTypeHelper(context).execute("time", localTime.toString());
            case LocalDateTime localDateTime ->
                standardTypeHelper(context).execute("datetime", localDateTime.toString());
            case PythonDateTimeValue(Instant instant) ->
                standardTypeHelper(context).execute("datetime", instant.toString());
            case PythonDateTimeValue(OffsetDateTime offsetDateTime) ->
                standardTypeHelper(context).execute("datetime", offsetDateTime.toString());
            case PythonDateTimeValue(ZonedDateTime zonedDateTime) -> standardTypeHelper(context).execute(
                "zoned_datetime",
                zonedDateTime.toOffsetDateTime().toString(),
                0,
                zonedDateTime.getZone() instanceof ZoneOffset ? null : zonedDateTime.getZone().getId()
            );
            case PythonDateTimeValue(Object other) -> coerceStandardTypeToContext(other, context);
            case Duration duration ->
                standardTypeHelper(context).execute("duration", duration.getSeconds(), duration.getNano());
            case ZoneOffset zoneOffset ->
                standardTypeHelper(context).execute("zone_offset", zoneOffset.getId(), 0);
            case UUID uuid -> standardTypeHelper(context).execute("uuid", uuid.toString());
            default -> value;
        };
    }

    /**
     * Tags the Java value of an element whose Python type is {@code datetime}, declared with
     * {@code Annotated[datetime, Instant]} (see {@code PythonDateTime}), so that it reaches Python as an
     * aware {@code datetime}. An {@code Instant}, {@code OffsetDateTime} or {@code ZonedDateTime} without
     * the tag stays the Java object: Python code that declares the Java type calls Java APIs with it.
     *
     * @param value The Java value
     * @return The tagged value, or the value itself when it is not one of those types
     */
    @UsedByGeneratedCode
    public static @Nullable Object pythonDateTime(@Nullable Object value) {
        return value instanceof Instant || value instanceof OffsetDateTime || value instanceof ZonedDateTime
            ? new PythonDateTimeValue(value)
            : value;
    }

    private static Value standardTypeHelper(Context context) {
        return PythonContextRuntime.helper(context, TO_PYTHON_STANDARD_TYPE);
    }

    static boolean isPythonType(Value value, String module, String typeName) {
        if (value == null || value.isNull() || !value.hasMembers()) {
            return false;
        }
        Value type = value.getMember("__class__");
        return type != null && type.hasMembers()
            && module.equals(PythonConversion.stringMember(type, "__module__"))
            && typeName.equals(PythonConversion.stringMember(type, "__name__"));
    }

    /**
     * Coerce arguments passed into a target Python context.
     *
     * @param context The target context
     * @param args The arguments
     * @return The coerced arguments
     */
    public static Object[] coerceArgumentsToContext(Context context, Object[] args) {
        boolean conversionRequired = false;
        for (Object arg : args) {
            if (!isInteropPrimitive(arg)) {
                conversionRequired = true;
                break;
            }
        }
        if (!conversionRequired) {
            return args;
        }
        return withContextConversion(context, () -> {
            Object[] result = new Object[args.length];
            for (int i = 0; i < args.length; i++) {
                result[i] = coerceToContext0(args[i], context);
            }
            return result;
        });
    }

    /**
     * Coerce the dependencies a pooled bean is constructed with into a context.
     *
     * <p>As {@link #coerceArgumentsToContext} except for a dependency that is a Python bean of a
     * single context: a singleton, or anything else that is not pooled. Such a bean cannot be
     * reconstructed elsewhere -- there is one Python object and it belongs to its own context -- so
     * the Java wrapper is passed instead, and calls through it return to the context that owns it.
     * Rebuilding it is not merely unsupported, it is wrong: two contexts would hold two objects
     * where the application asked for one.
     *
     * <p>This is the same choice module injection makes for the same reason, and it is what the
     * compile-time warning about a pooled type depending on a singleton Python bean is naming: the
     * dependency works, and the work behind it runs in one context however many the pool has.
     *
     * @param context The target context
     * @param args The dependencies, already resolved by injection
     * @return The arguments to construct with
     */
    public static Object[] coerceDependenciesToContext(Context context, Object[] args) {
        Object[] pinned = null;
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof ValueCoercible && !(args[i] instanceof PooledValueCoercible)) {
                if (pinned == null) {
                    pinned = args.clone();
                }
                // a placeholder the coercion leaves alone, replaced with the wrapper below
                pinned[i] = null;
            }
        }
        if (pinned == null) {
            return coerceArgumentsToContext(context, args);
        }
        Object[] coerced = coerceArgumentsToContext(context, pinned);
        for (int i = 0; i < args.length; i++) {
            if (pinned[i] == null && args[i] != null) {
                coerced[i] = args[i];
            }
        }
        return coerced;
    }

    /**
     * The Python object standing in for an AOP proxy of a Python class.
     * <p>
     * A generated proxy of a Python class (the scoped proxy of a {@code @Refreshable} factory bean, for
     * example) is a subclass of the generated stub, or an implementation of the generated interface, that
     * stands in for the bean its scope currently holds; it has no Python object of its own. Python code
     * receiving the proxy gets a Python scoped proxy of the same class instead: every attribute read, write
     * and method call is forwarded to the Python object of the bean the proxy resolves through its scope at
     * that moment, so a refreshed or replaced bean is seen by Python callers the way Java callers see it.
     * The Python proxy is created once per proxy instance and context. The target is not resolved here:
     * a lazy proxy resolves it on the first use from Python, and a target that turns out to be a Java
     * object (a Java implementation of a Python abstract base class) is forwarded to as the host object
     * it is. The Python proxy carries the AOP proxy as its host object reference, so when Python hands
     * it back to Java (a method returning the injected bean) Java receives the AOP proxy again, with its
     * scope and interceptors, rather than the bean the scope holds at that moment.
     *
     * @param proxy The proxy, a generated stub instance or an implementation of a generated interface
     * @return The Python scoped proxy of the intercepted target
     * @since 5.2.0
     */
    @UsedByGeneratedCode
    public static Value interceptedTargetValue(InterceptedProxy<?> proxy) {
        return interceptedTargetValue(proxy, PythonContextRuntime.getContext());
    }

    /**
     * The Python scoped proxy of an AOP proxy of a Python class in a given context; see
     * {@link #interceptedTargetValue(InterceptedProxy)}. A proxy handed to a pooled or event-loop
     * context gets a scoped proxy of that context, whose target is resolved for that context, since
     * a value of the primary context cannot be used there.
     *
     * @param proxy The proxy, a generated stub instance or an implementation of a generated interface
     * @param context The context the scoped proxy is for
     * @return The Python scoped proxy of the intercepted target in that context
     */
    static Value interceptedTargetValue(InterceptedProxy<?> proxy, Context context) {
        return PythonContextRuntime.withExecutionFrame(context, () -> {
            PythonContextRegistry.ContextState state = PythonContextRegistry.state(context);
            synchronized (state.scopedProxies) {
                Value scopedProxy = state.scopedProxies.get(proxy);
                if (scopedProxy != null) {
                    return scopedProxy;
                }
            }
            // the Python class of the generated type the proxy extends or implements; the target itself is
            // not resolved here, a lazy proxy resolves it on the first use
            PythonContextRuntime.PythonClassReference classReference = pythonClassReference(proxy.getClass());
            Value pythonClass = classReference != null
                ? PythonContextRuntime.findClass(classReference, context)
                : interceptedTargetObject(proxy, context).getMetaObject();
            Value scopedProxy = PythonContextRuntime.helper(context, SCOPED_PROXY_FACTORY)
                .execute(pythonClass, (ProxyExecutable) arguments -> interceptedTargetObject(proxy, context), new ValueCoercible.HostObjectReference(proxy));
            synchronized (state.scopedProxies) {
                Value existing = state.scopedProxies.putIfAbsent(proxy, scopedProxy);
                return existing == null ? scopedProxy : existing;
            }
        });
    }

    /**
     * Whether a value is an AOP proxy of a generated Python type without a Python object of its own: a
     * proxy implementing a generated interface, which Python code receives as a Python scoped proxy.
     * Decided from the proxy type alone, so a lazy proxy is not resolved by the conversion.
     *
     * @param value The value
     * @return {@code true} for a proxy of a generated Python interface
     */
    static boolean isPythonInterfaceProxy(@Nullable Object value) {
        return value instanceof InterceptedProxy<?> && !(value instanceof ValueCoercible) && pythonClassReference(value.getClass()) != null;
    }

    /**
     * The object the Python scoped proxy forwards to, resolved through the scope on every use: the Python
     * object of a Python target, or the host object of a Java one (a Java implementation of a Python
     * abstract base class behind a scoped proxy), whose interface methods Python calls as on any Java
     * object. In a context other than the one of the target, a pooled target is its object of that
     * context, and the wrapper of a bean of one context is the host object it is, whose calls return to
     * the context that owns it.
     */
    private static Value interceptedTargetObject(InterceptedProxy<?> proxy, Context context) {
        Object target = proxy.interceptedTarget();
        if (target instanceof PooledValueCoercible pooled) {
            return coercePooledValue(pooled, context);
        }
        if (target instanceof ValueCoercible valueCoercible) {
            Value value = valueCoercible.asPolyglotValue();
            if (isValueInContext(value, context)) {
                return value;
            }
        }
        return context.asValue(target);
    }

    /**
     * The Python class reference of a generated type in the hierarchy of a class: its superclasses and the
     * interfaces they implement carry the {@link PythonClass} annotation of the generated stub or interface.
     */
    private static PythonContextRuntime.@Nullable PythonClassReference pythonClassReference(Class<?> type) {
        return PYTHON_CLASS_REFERENCES.get(type).orElse(null);
    }

    private static PythonContextRuntime.@Nullable PythonClassReference findPythonClassReference(Class<?> type) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            PythonClass annotation = current.getAnnotation(PythonClass.class);
            if (annotation != null) {
                return pythonClassReference(annotation);
            }
            for (Class<?> anInterface : current.getInterfaces()) {
                PythonContextRuntime.PythonClassReference reference = pythonClassReference(anInterface);
                if (reference != null) {
                    return reference;
                }
            }
        }
        return null;
    }

    private static PythonContextRuntime.PythonClassReference pythonClassReference(PythonClass annotation) {
        return new PythonContextRuntime.PythonClassReference(
            annotation.packageName(),
            annotation.rootName(),
            annotation.nestedMemberNames(),
            annotation.displayName(),
            annotation.cacheKey()
        );
    }

    /**
     * Assign a member on a Python value after coercing the value into the same context.
     *
     * @param target The Python object to update
     * @param name The member name
     * @param value The member value
     */
    @UsedByGeneratedCode
    public static void putMember(Value target, String name, @Nullable Object value) {
        Context context = target.getContext();
        memberSetter(context).executeVoid(target, name, value == null ? PythonContextRuntime.none(context) : coerceToContext(value, context));
    }

    /**
     * Assign a member on a Python value, handing a Java collection or a generated wrapper to Python
     * as the host object it is instead of a converted copy.
     *
     * <p>Used by the generated wrapper of an introspected class whose state is owned by its Java
     * fields (the object was created from Java or loaded from storage): the Python attribute then is
     * the Java collection, so an item added or removed in Python is added or removed from the Java
     * field, and a nested object is the Java wrapper, so a write to its attribute reaches the Java
     * field of that wrapper. A frozen dataclass, a polyglot value or a value of a standard type is
     * coerced as by {@link #putMember(Value, String, Object)}.</p>
     *
     * @param target The Python object to update
     * @param name The member name
     * @param value The member value
     */
    @UsedByGeneratedCode
    public static void putMemberByReference(Value target, String name, @Nullable Object value) {
        Context context = target.getContext();
        Object member = switch (value) {
            case null -> PythonContextRuntime.none(context);
            case Collection<?> _, Map<?, ?> _ when !isGuestBackedCollection(value) -> value;
            case PooledValueCoercible _, ValueCoercible _ when !(value instanceof Enum<?>) -> value;
            default -> coerceToContext(value, context);
        };
        memberSetter(context).executeVoid(target, name, member);
    }

    /**
     * Assign several members on a Python value in a single guest call.
     *
     * <p>Rebuilding a dataclass in a pooled context writes every field; doing that with one helper
     * invocation instead of one per field removes most of the per-field interop cost.</p>
     *
     * @param target The Python object to update
     * @param names The member names
     * @param values The member values, positionally matching {@code names}
     */
    @UsedByGeneratedCode
    public static void putMembers(Value target, String[] names, @Nullable Object[] values) {
        if (names.length != values.length) {
            throw new IllegalArgumentException("Member names and values differ in length");
        }
        if (names.length == 0) {
            return;
        }
        Context context = target.getContext();
        @Nullable Object[] members = coerceArgumentsToContext(context, values);
        for (int i = 0; i < members.length; i++) {
            if (members[i] == null) {
                if (members == values || members.getClass() != Object[].class) {
                    // the values may be a String[] (or another array type) passed as Object[], which
                    // cannot hold the None Value
                    members = Arrays.copyOf(members, members.length, Object[].class);
                }
                members[i] = PythonContextRuntime.none(context);
            }
        }
        PythonContextRuntime.propertiesSetter(context).executeVoid(target, names, members);
    }

    /**
     * Convert an injected Java member into a Python-context-local value suitable for async code.
     *
     * @param target The target Python object receiving the member.
     * @param value The Java value to expose.
     * @return A value that adapts Java async method results to Python awaitables.
     */
    public static @Nullable Object asyncMemberValue(Value target, @Nullable Object value) {
        if (isInteropPrimitive(value)) {
            return value;
        }
        return asyncMemberValue(target.getContext(), value);
    }

    static @Nullable Object asyncMemberValue(Context context, @Nullable Object value) {
        if (isInteropPrimitive(value)) {
            return value;
        }
        if (value instanceof CompletionStage<?> completionStage) {
            return PythonAsyncioRuntime.toAwaitable(context, completionStage);
        }
        if (value instanceof PooledValueCoercible || value instanceof Value) {
            return coerceToContext(value, context);
        }
        if (value instanceof ValueCoercible valueCoercible) {
            // a Python bean awaited from an event-loop context must run there
            Value beanValue = PythonContextRuntime.asyncBeanValue(valueCoercible, context);
            if (beanValue != null) {
                return beanValue;
            }
        }
        return asyncMemberFactory(context).execute(value, ASYNC_MEMBER_ADAPTER, context);
    }

    /**
     * Convert a constructor argument of an instance whose class declares coroutine methods: Python beans and host
     * beans as async members, other values as a constructor call converts them.
     *
     * @param context The context the instance is created in
     * @param value The Java constructor argument
     * @return The context-local argument
     */
    static @Nullable Object asyncConstructorArgument(Context context, @Nullable Object value) {
        if (isInteropPrimitive(value) || value instanceof PooledValueCoercible || value instanceof Value) {
            return coerceToContext(value, context);
        }
        if (value instanceof ValueCoercible || value instanceof CompletionStage<?>) {
            return asyncMemberValue(context, value);
        }
        Object converted = coerceToContext(value, context);
        return converted == value ? asyncMemberValue(context, value) : converted;
    }

    private static boolean isInteropPrimitive(@Nullable Object value) {
        return value == null
            || value instanceof Byte
            || value instanceof Short
            || value instanceof Integer
            || value instanceof Long
            || value instanceof Float
            || value instanceof Double
            || value instanceof Boolean
            || value instanceof Character
            || value instanceof String;
    }

    private static boolean isInteropPrimitiveNumber(Value value) {
        if (!value.isNumber()) {
            return false;
        }
        return value.fitsInByte()
            || value.fitsInShort()
            || value.fitsInInt()
            || value.fitsInLong()
            || value.fitsInFloat()
            || value.fitsInDouble();
    }

    private static Value memberSetter(Context context) {
        return PythonContextRuntime.helper(context, PUT_MEMBER);
    }

    private static Value asyncMemberFactory(Context context) {
        return PythonContextRuntime.helper(context, ASYNC_MEMBER_VALUE);
    }

    /**
     * Copy simple and host-backed Python instance members into another context.
     *
     * @param source The source Python object.
     * @param target The target Python object.
     */
    public static void copyTransferableMembers(@Nullable Value source, @Nullable Value target) {
        copyTransferableMembers(source, target, Set.of());
    }

    /**
     * Copy simple and host-backed Python instance members into another context, resolving injected Python beans
     * for the target context.
     *
     * @param source The source Python object.
     * @param target The target Python object.
     * @param skippedMembers Members the target owns and that are not copied
     */
    static void copyTransferableMembers(@Nullable Value source, @Nullable Value target, Set<String> skippedMembers) {
        if (source == null || target == null || PythonConversion.isNone(source) || PythonConversion.isNone(target) || !source.hasMembers()) {
            return;
        }
        for (String key : transferableMemberNames(source)) {
            if (key.startsWith("__") || skippedMembers.contains(key)) {
                continue;
            }
            Value member = source.getMember(key);
            Object transferable = transferableMember(member, target.getContext());
            if (transferable != null) {
                putMember(target, key, transferable);
            }
        }
    }

    static List<String> transferableMemberNames(Value source) {
        Value names = PythonContextRuntime.helper(source.getContext(), TRANSFERABLE_MEMBER_NAMES);
        Value result = names.execute(source);
        List<String> keys = new ArrayList<>();
        if (result.hasArrayElements()) {
            for (long i = 0; i < result.getArraySize(); i++) {
                keys.add(result.getArrayElement(i).asString());
            }
        }
        return keys;
    }

    private static @Nullable Object transferableMember(@Nullable Value member, Context targetContext) {
        if (member == null || PythonConversion.isNone(member)) {
            return null;
        }
        if (member.isHostObject()) {
            return member.asHostObject();
        }
        if (member.isProxyObject() && member.asProxyObject() instanceof ValueCoercible valueCoercible) {
            return PythonContextRuntime.asyncBeanValue(valueCoercible, targetContext);
        }
        if (member.isBoolean()) {
            return member.asBoolean();
        }
        if (member.isString()) {
            return member.asString();
        }
        if (isInteropPrimitiveNumber(member)) {
            return member.as(Object.class);
        }
        return null;
    }

    /**
     * Complete a future with the first item of a publisher: the publisher is subscribed to, a single
     * item is requested and the subscription is cancelled once it arrives; an empty publisher
     * completes the future with {@code null}.
     *
     * @param publisher The publisher
     * @return The future completed by the publisher
     */
    static PythonAsyncioRuntime.PythonCompletableFuture scalarFuture(Publisher<?> publisher) {
        return scalarFuture(publisher, null);
    }

    /**
     * Complete a future with the first item of a publisher subscribed within a reactive context.
     *
     * @param publisher The publisher
     * @param reactiveContext The reactive context of the subscription, or {@code null} for none
     * @return The future completed by the publisher
     * @see #scalarFuture(Publisher)
     */
    static PythonAsyncioRuntime.PythonCompletableFuture scalarFuture(Publisher<?> publisher, @Nullable PythonReactiveContext reactiveContext) {
        PythonAsyncioRuntime.PythonCompletableFuture future = new PythonAsyncioRuntime.PythonCompletableFuture();
        PythonPublishers.subscribe(publisher, new ScalarPublisherSubscriber(future), reactiveContext);
        return future;
    }

    /**
     * Scalar reactive await bridge. It requests a single item, completes with the first value, and cancels upstream.
     */
    private static final class ScalarPublisherSubscriber implements Subscriber<Object> {
        private final PythonAsyncioRuntime.PythonCompletableFuture future;
        private final AtomicReference<@Nullable Subscription> subscription = new AtomicReference<>();
        private final AtomicBoolean done = new AtomicBoolean();

        private ScalarPublisherSubscriber(PythonAsyncioRuntime.PythonCompletableFuture future) {
            this.future = future;
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            if (!this.subscription.compareAndSet(null, subscription)) {
                subscription.cancel();
                return;
            }
            future.setCancelCallback(subscription::cancel);
            if (future.isCancelled()) {
                subscription.cancel();
            } else {
                subscription.request(1);
            }
        }

        @Override
        public void onNext(Object value) {
            if (done.compareAndSet(false, true)) {
                future.complete(value);
                Subscription current = subscription.get();
                if (current != null) {
                    current.cancel();
                }
            }
        }

        @Override
        public void onError(Throwable throwable) {
            if (done.compareAndSet(false, true)) {
                future.completeExceptionally(throwable);
            }
        }

        @Override
        public void onComplete() {
            if (done.compareAndSet(false, true)) {
                future.complete(null);
            }
        }
    }

    private static final class ContextConversion {
        private final Context context;
        private @Nullable IdentityHashMap<PooledValueCoercible, Value> values;
        private @Nullable IdentityHashMap<PooledValueCoercible, Boolean> inProgress;
        private @Nullable IdentityHashMap<Object, @Nullable Object[]> arrayCopies;

        private ContextConversion(Context context) {
            this.context = context;
        }

        private @Nullable Object @Nullable [] copyOf(Object array) {
            return arrayCopies == null ? null : arrayCopies.get(array);
        }

        private void rememberCopy(Object array, @Nullable Object[] copy) {
            if (arrayCopies == null) {
                arrayCopies = new IdentityHashMap<>();
            }
            arrayCopies.put(array, copy);
        }

        private @Nullable Value get(PooledValueCoercible value) {
            return values == null ? null : values.get(value);
        }

        private void remember(PooledValueCoercible source, Value value) {
            if (values == null) {
                values = new IdentityHashMap<>();
            }
            values.put(source, value);
        }

        private boolean begin(PooledValueCoercible value) {
            if (inProgress == null) {
                inProgress = new IdentityHashMap<>();
            }
            return inProgress.put(value, Boolean.TRUE) == null;
        }

        private void end(PooledValueCoercible value) {
            if (inProgress != null) {
                inProgress.remove(value);
            }
        }
    }

    /**
     * Adapter invoked from Python async member facades.
     */
    @Experimental
    public static final class AsyncMemberAdapter {
        private AsyncMemberAdapter() {
        }

        /**
         * Adapt host values returned from Java members to values Python async code can consume.
         *
         * @param context The target Python context.
         * @param value The host value.
         * @return The adapted value.
         */
        public @Nullable Object adapt(Context context, @Nullable Object value) {
            Value awaitable = adaptAwaitable(context, value);
            if (awaitable != null) {
                return awaitable;
            }
            return value;
        }

        /**
         * Adapt a host async value returned from a Java member to a Python awaitable.
         *
         * @param context The target Python context.
         * @param value The host value.
         * @return The adapted Python awaitable, or null when the value is not async.
         */
        public @Nullable Value adaptAwaitable(Context context, @Nullable Object value) {
            return adaptAwaitable(context, value, null);
        }

        /**
         * Adapt a host async value returned from a Java member to a Python awaitable; a publisher is
         * subscribed within the reactive context of the awaiting coroutine, so the Reactor context
         * of the subscriber that started the coroutine (a reactive transaction status, for instance)
         * reaches it.
         *
         * @param context The target Python context.
         * @param value The host value.
         * @param reactiveContext The reactive context of the coroutine, or {@code null} for none.
         * @return The adapted Python awaitable, or null when the value is not async.
         */
        public @Nullable Value adaptAwaitable(Context context, @Nullable Object value, @Nullable PythonReactiveContext reactiveContext) {
            if (value instanceof CompletionStage<?> completionStage) {
                return PythonAsyncioRuntime.toAwaitable(context, completionStage);
            }
            if (value != null && Publishers.isConvertibleToPublisher(value)) {
                // lazily subscribed, within the coroutine's reactive context: awaiting requests one item,
                // as_async_iterable takes the publisher itself
                return PythonAsyncioRuntime.publisherAwaitable(context, value, reactiveContext);
            }
            if (value instanceof Value polyglotValue) {
                if (polyglotValue.isHostObject()) {
                    Object hostObject = polyglotValue.asHostObject();
                    if (hostObject instanceof CompletionStage<?> completionStage) {
                        return PythonAsyncioRuntime.toAwaitable(context, completionStage);
                    }
                    if (Publishers.isConvertibleToPublisher(hostObject)) {
                        return PythonAsyncioRuntime.publisherAwaitable(context, hostObject, reactiveContext);
                    }
                }
                try {
                    return PythonAsyncioRuntime.toAwaitable(context, polyglotValue.as(CompletionStage.class));
                } catch (RuntimeException e) {
                    // Fall through and return the original value.
                }
            }
            return null;
        }

        /**
         * Subscribe to a publisher for its first item: the stage of a Python {@code await}.
         *
         * @param value The publisher, or a value convertible to one
         * @param reactiveContext The reactive context of the awaiting coroutine, or {@code null} for none
         * @return The stage, or {@code null} when the value is not a publisher
         */
        static @Nullable CompletionStage<?> publisherStage(@Nullable Object value, @Nullable PythonReactiveContext reactiveContext) {
            if (!Publishers.isConvertibleToPublisher(value)) {
                return null;
            }
            Publisher<?> publisher;
            try {
                publisher = Publishers.convertToPublisher(ConversionService.SHARED, value);
            } catch (RuntimeException e) {
                return null;
            }
            return scalarFuture(publisher, reactiveContext);
        }
    }

    /**
     * A Java instant bound for Python as an aware {@code datetime}; see {@link #pythonDateTime(Object)}.
     *
     * @param value The Java value
     */
    private record PythonDateTimeValue(Object value) {
    }

    /**
     * The object a wrapper is handed over as, and the back-reference it keeps.
     *
     * @param object The Python object
     * @param owner The back-reference
     */
    record HandedOver(Value object, PythonHostMembers.HandedOverOwner owner) {
    }

    /**
     * A copy a wrapper of another context was handed over as, and its back-reference, which holds the
     * property values of the wrapper the copy agrees with.
     *
     * @param copy The copy
     * @param owner The back-reference
     */
    record HandedOverCopy(Value copy, PythonHostMembers.HandedOverOwner owner) {
    }
}
