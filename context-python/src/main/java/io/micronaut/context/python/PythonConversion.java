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

import io.micronaut.context.python.annotation.PythonClass;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;

/**
 * Conversion of Python values to Java: none checks, scalars, collections, optionals, enums and the
 * generated wrapper types.
 * <p>
 * Maintainer notes. The public methods are called by generated bridge code (see
 * {@code PythonStubGenerator}) on every value that crosses from Python to Java, so they sit on the
 * hot path: keep them free of meta-object lookups and string formatting. The package-private methods
 * are the per-type converters {@link PythonCoercion} and {@link #convertValue} dispatch to. Every
 * converter follows the same rules: {@code None} converts to {@code null} (or an empty
 * {@link Optional}), a value that is already a host object of the target type is returned as is,
 * a generated wrapper ({@link ValueCoercible}) is unwrapped rather than copied, and a conversion
 * that cannot be done is an exception, never an empty result, so a bad element does not silently
 * shrink a collection.
 *
 * @since 5.2.0
 */
@Internal
public final class PythonConversion {

    private static final String UTC_OFFSET = "__micronaut_utc_offset";
    private static final int MAX_META_PARENT_DEPTH = 16;

    private static final String LEN = "__len__";

    private static final String GETITEM = "__getitem__";

    private static final String ISOFORMAT = "isoformat";
    /** The Python datetime module, and its datetime type. */
    private static final String DATETIME = "datetime";
    /** The time zone attribute of a Python time or datetime. */
    private static final String TZINFO = "tzinfo";

    private static final String FROM_POLYGLOT_VALUE = "fromPolyglotValue";

    /** The Java package of the classes of a top-level Python module. */
    private static final String TOP_LEVEL_PACKAGE = "python";

    /**
     * Per declared wrapper type, the generated subclass factory for the Python classes seen as values of
     * that type, keyed by the Python class name; an empty entry records a Python class with no generated
     * subclass wrapper (the declared type itself included).
     */
    private static final ClassValue<ConcurrentHashMap<String, Optional<Method>>> SUBCLASS_FACTORIES = new ClassValue<>() {
        @Override
        protected ConcurrentHashMap<String, Optional<Method>> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    /**
     * The Python class a generated wrapper type is generated for, from its {@code PythonClass} annotation:
     * the reference and the key of the class in the per-context class cache. Empty for a type that is not a
     * generated wrapper.
     */
    private static final ClassValue<Optional<OwnPythonClass>> OWN_PYTHON_CLASSES = new ClassValue<>() {
        @Override
        protected Optional<OwnPythonClass> computeValue(Class<?> type) {
            PythonClass annotation = type.getAnnotation(PythonClass.class);
            if (annotation == null) {
                return Optional.empty();
            }
            PythonContextRuntime.PythonClassReference reference = new PythonContextRuntime.PythonClassReference(
                annotation.packageName(),
                annotation.rootName(),
                annotation.nestedMemberNames(),
                annotation.displayName(),
                annotation.cacheKey()
            );
            return Optional.of(new OwnPythonClass(annotation, PythonContextRuntime.classCacheKey(reference)));
        }
    };

    /**
     * The wrappers built so far by the inbound conversion running on this thread, by the Python object
     * they wrap; unbound when no conversion runs.
     */
    private static final ScopedValue<ConvertedObjects> CONVERSION = ScopedValue.newInstance();

    private PythonConversion() {
    }

    /**
     * Wraps a Python object as a generated wrapper type, one wrapper per Python object for the whole
     * conversion: the objects reached from it (the elements of a list attribute, an attribute holding
     * another wrapped object) are wrapped within the same conversion, and one reached through two paths,
     * or through a cycle, is the same wrapper on both. A Java runtime that tells objects apart by
     * identity (a graph database session, a persistence context) then sees one object where Python has
     * one. Called by the generated {@code fromPolyglotValue} factory; the constructor registers the
     * wrapper through {@link #converting} before it converts the attributes.
     *
     * @param value       The Python object
     * @param constructor The constructor of the wrapper type
     * @param <T>         The wrapper type
     * @return The wrapper
     */
    @UsedByGeneratedCode
    public static <T> T wrapOnce(Value value, PolyglotValueConverter<T> constructor) {
        return inConversion(conversion -> {
            T wrapper = constructor.convert(value);
            conversion.put(value, wrapper);
            return wrapper;
        });
    }

    /**
     * Runs a conversion within the conversion running on this thread, or as a new one: the elements of a
     * container converted on their own (a {@code list[Node]} parameter) share one conversion, so an object
     * in the container twice is one wrapper.
     */
    private static <T> T inConversion(Function<ConvertedObjects, T> body) {
        if (CONVERSION.isBound()) {
            return body.apply(CONVERSION.get());
        }
        ConvertedObjects conversion = new ConvertedObjects();
        return ScopedValue.where(CONVERSION, conversion).call(() -> body.apply(conversion));
    }

    /**
     * The wrapper the running conversion already built for a Python object.
     *
     * @param value The Python object
     * @param type  The wrapper type
     * @return The wrapper, or {@code null} when no conversion runs or it has not wrapped the object as
     * that type
     */
    @UsedByGeneratedCode
    public static @Nullable Object converted(Value value, Class<?> type) {
        if (!CONVERSION.isBound()) {
            return null;
        }
        Object wrapper = CONVERSION.get().get(value);
        return type.isInstance(wrapper) ? wrapper : null;
    }

    /**
     * Registers the wrapper of a Python object with the running conversion while the wrapper is being
     * constructed, before its attributes are converted, so a cycle back to the object ends at the
     * wrapper. Without a running conversion this does nothing.
     *
     * @param value   The Python object
     * @param wrapper The wrapper under construction
     */
    @UsedByGeneratedCode
    public static void converting(Value value, Object wrapper) {
        if (CONVERSION.isBound()) {
            CONVERSION.get().put(value, wrapper);
        }
    }

    /**
     * Returns whether the value represents Java null or Python None.
     *
     * <p>Python {@code None} is an interop null, so {@link Value#isNull()} is the complete check. This
     * method is on the hot path of every bridge call and conversion, so it must not touch the meta
     * object or the string representation of the value.</p>
     *
     * @param value The polyglot value
     * @return Whether the value represents Java null or Python None
     */
    public static boolean isNone(@Nullable Value value) {
        return value == null || value.isNull();
    }

    /**
     * The value a single Java object is converted from: a Java {@link Optional} that Python passes where its
     * content is expected (a route hinted {@code -> Book | None} that returns a repository's
     * {@code findById(...)}) is its value, or {@code null} (None) when it is empty, as Micronaut reads an
     * Optional a Java route returns. Any other value is itself. Without this, the generated wrapper of a
     * Python class would read its attributes from the Optional, which has none of them, and stand for an
     * empty instance. Called by the generated {@code fromPolyglotValue} factory.
     *
     * @param value The value Python passed
     * @return The content of a Java Optional, {@code null} for an empty one, or the value itself
     */
    @UsedByGeneratedCode
    public static @Nullable Value optionalContent(@Nullable Value value) {
        Value content = value;
        while (content != null && content.isHostObject() && content.asHostObject() instanceof Optional<?> optional) {
            if (optional.isEmpty()) {
                return null;
            }
            Context context = content.getContext();
            content = context == null ? Value.asValue(optional.get()) : context.asValue(optional.get());
        }
        return content;
    }

    /**
     * Converts a finite Python {@code decimal.Decimal} through its exact decimal representation,
     * retaining precision and scale without a binary floating-point intermediate.
     *
     * @param value The Python decimal
     * @return The decimal value
     */
    static BigDecimal convertBigDecimal(Value value) {
        if (!value.invokeMember("is_finite").asBoolean()) {
            throw new IllegalArgumentException("Non-finite decimal.Decimal cannot be converted to BigDecimal");
        }
        return new BigDecimal(value.invokeMember("__str__").asString());
    }

    /**
     * Convert a Python {@code datetime.date} through its ISO 8601 form, the one representation both
     * sides parse identically.
     *
     * @param value The Python date
     * @return The local date
     */
    static LocalDate convertLocalDate(Value value) {
        return LocalDate.parse(value.invokeMember(ISOFORMAT).asString());
    }

    /**
     * Convert a naive Python {@code datetime.time}. An aware time (one with {@code tzinfo}) is
     * refused: {@link LocalTime} has no zone and dropping it would change the instant.
     *
     * @param value The Python time
     * @return The local time
     */
    static LocalTime convertLocalTime(Value value) {
        rejectAware(value, "time");
        return LocalTime.parse(value.invokeMember(ISOFORMAT).asString());
    }

    /**
     * Convert a naive Python {@code datetime.datetime}; aware values are refused for the reason given
     * on {@link #convertLocalTime}.
     *
     * @param value The Python datetime
     * @return The local date-time
     */
    static LocalDateTime convertLocalDateTime(Value value) {
        rejectAware(value, DATETIME);
        return LocalDateTime.parse(value.invokeMember(ISOFORMAT).asString());
    }

    /**
     * Convert an aware Python {@code datetime.datetime} to the {@link OffsetDateTime} at the offset
     * its {@code tzinfo} answers for it. A naive value is refused: it names no instant, and guessing
     * a zone for it would silently shift it.
     *
     * @param value The Python datetime
     * @return The offset date-time
     */
    static OffsetDateTime convertOffsetDateTime(Value value) {
        requireAware(value, OffsetDateTime.class);
        return OffsetDateTime.parse(value.invokeMember(ISOFORMAT).asString());
    }

    /**
     * Convert an aware Python {@code datetime.datetime} to the {@link Instant} it denotes; naive
     * values are refused for the reason given on {@link #convertOffsetDateTime}.
     *
     * @param value The Python datetime
     * @return The instant
     */
    static Instant convertInstant(Value value) {
        requireAware(value, Instant.class);
        return OffsetDateTime.parse(value.invokeMember(ISOFORMAT).asString()).toInstant();
    }

    /**
     * Convert an aware Python {@code datetime.datetime} to a {@link ZonedDateTime}. A region zone
     * ({@code zoneinfo.ZoneInfo}, or a pytz zone) is kept as the Java region of the same name, so the
     * value keeps following its zone's rules; any other {@code tzinfo} becomes its fixed offset.
     * Naive values are refused for the reason given on {@link #convertOffsetDateTime}.
     *
     * @param value The Python datetime
     * @return The zoned date-time
     */
    static ZonedDateTime convertZonedDateTime(Value value) {
        requireAware(value, ZonedDateTime.class);
        OffsetDateTime offsetDateTime = OffsetDateTime.parse(value.invokeMember(ISOFORMAT).asString());
        ZoneId region = regionOf(value);
        return region != null ? offsetDateTime.atZoneSameInstant(region) : offsetDateTime.toZonedDateTime();
    }

    /**
     * Convert a Python {@code datetime.datetime} for a parameter that does not say which Java type it
     * wants: a naive value is a {@link LocalDateTime}, an aware one in a region zone a
     * {@link ZonedDateTime} and any other aware one an {@link OffsetDateTime}. Each converts back to an
     * equal Python value.
     *
     * @param value The Python datetime
     * @return The Java date-time
     */
    static Object convertDateTime(Value value) {
        if (!isAware(value)) {
            return convertLocalDateTime(value);
        }
        return regionOf(value) != null ? convertZonedDateTime(value) : convertOffsetDateTime(value);
    }

    /**
     * Whether a Python {@code datetime.datetime} is aware, that is whether its {@code tzinfo} gives it
     * an offset. A {@code tzinfo} whose {@code utcoffset} answers {@code None} leaves the value naive, as
     * Python itself defines it.
     *
     * @param value A Python {@code datetime.datetime}
     * @return whether it is aware
     */
    static boolean isAware(Value value) {
        Value tzinfo = value.getMember(TZINFO);
        if (tzinfo == null || isNone(tzinfo)) {
            return false;
        }
        Value offset = value.invokeMember("utcoffset");
        return offset != null && !isNone(offset);
    }

    /**
     * @param value An aware Python {@code datetime.datetime}
     * @return the Java region of its zone, or {@code null} when its {@code tzinfo} is not a named
     * region Java knows
     */
    private static @Nullable ZoneId regionOf(Value value) {
        Value tzinfo = value.getMember(TZINFO);
        if (tzinfo == null || isNone(tzinfo)) {
            return null;
        }
        // zoneinfo.ZoneInfo names its region "key", pytz "zone"
        String name = tzinfo.hasMember("key") ? stringMemberOrNull(tzinfo, "key") : null;
        if (name == null && tzinfo.hasMember("zone")) {
            name = stringMemberOrNull(tzinfo, "zone");
        }
        if (name == null) {
            return null;
        }
        try {
            return ZoneId.of(name);
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static @Nullable String stringMemberOrNull(Value value, String name) {
        Value member = value.getMember(name);
        return member != null && member.isString() ? member.asString() : null;
    }

    private static void requireAware(Value value, Class<?> targetType) {
        if (!isAware(value)) {
            throw new IllegalArgumentException("Naive datetime.datetime values cannot be converted to "
                + targetType.getName() + ": give the value a tzinfo, such as datetime.timezone.utc");
        }
    }

    /**
     * Convert a Python {@code datetime.timedelta} from its normalised {@code days}, {@code seconds}
     * and {@code microseconds} members (Python keeps seconds and microseconds non-negative and
     * pushes the sign into days, so the three add up).
     *
     * @param value The Python timedelta
     * @return The duration
     */
    static Duration convertDuration(Value value) {
        long days = value.getMember("days").asLong();
        long seconds = value.getMember("seconds").asLong();
        long microseconds = value.getMember("microseconds").asLong();
        return Duration.ofDays(days).plusSeconds(seconds).plusNanos(Math.multiplyExact(microseconds, 1_000));
    }

    /**
     * Convert a fixed-offset {@code datetime.timezone} to a {@link ZoneOffset}. Other {@code tzinfo}
     * implementations (zoneinfo regions, whose offset depends on the instant) are refused, and so is
     * an offset with sub-second precision, which {@link ZoneOffset} cannot express. The offset is
     * read by a helper of the runtime module so this class does not depend on {@code tzinfo}
     * internals.
     *
     * @param value The Python timezone
     * @return The zone offset
     */
    static ZoneOffset convertZoneOffset(Value value) {
        if (!PythonCoercion.isPythonType(value, DATETIME, "timezone")) {
            throw new IllegalArgumentException("Only fixed-offset datetime.timezone values can be converted to ZoneOffset");
        }
        Value offsetValue = PythonContextRuntime.helper(value.getContext(), UTC_OFFSET).execute(value);
        Duration offset = convertDuration(offsetValue);
        if (offset.getNano() != 0) {
            throw new IllegalArgumentException("datetime.timezone offset must be an exact number of seconds");
        }
        return ZoneOffset.ofTotalSeconds(Math.toIntExact(offset.getSeconds()));
    }

    /**
     * Convert a Python {@code uuid.UUID} through its canonical string form.
     *
     * @param value The Python UUID
     * @return The UUID
     */
    static UUID convertUuid(Value value) {
        return UUID.fromString(value.invokeMember("__str__").asString());
    }

    /**
     * Refuse an aware {@code datetime} value where a naive Java type is expected.
     *
     * @param value The Python time or datetime
     * @param typeName The Python type name for the message
     */
    private static void rejectAware(Value value, String typeName) {
        Value tzinfo = value.getMember(TZINFO);
        if (tzinfo != null && !isNone(tzinfo)) {
            throw new IllegalArgumentException("Aware datetime." + typeName + " values cannot be converted to a naive Java type"
                + (DATETIME.equals(typeName)
                    ? ": declare the type as java.time.Instant, OffsetDateTime or ZonedDateTime, for example Annotated[datetime, Instant]"
                    : ""));
        }
    }

    /**
     * Read a string member, treating a missing member and {@code None} alike.
     *
     * @param value The Python object
     * @param name The member name
     * @return The member as a string, or {@code null}
     */
    static @Nullable String stringMember(Value value, String name) {
        Value member = value.getMember(name);
        return member == null || member.isNull() ? null : member.asString();
    }

    /**
     * The wrapper of a Python object for the generated subclass it is an instance of, when the object's
     * own class is a generated subclass of the declared wrapper type: a Python subclass instance passed
     * or returned as its Python base type then keeps its runtime type, and with it its introspection.
     * Returns {@code null} when the object is of the declared type itself, of a class with no generated
     * wrapper, or not a Python object at all, in which case the caller wraps it as the declared type.
     *
     * <p>The lookup reads the module and qualified name of the object's class; the resolved factory
     * is cached per declared type and Python class.</p>
     *
     * @param value        The Python object
     * @param declaredType The declared wrapper type
     * @param <T>          The declared wrapper type
     * @return The wrapper of the object's own generated class, or {@code null}
     */
    @UsedByGeneratedCode
    public static <T> @Nullable T subclassWrapper(@Nullable Value value, Class<T> declaredType) {
        if (value == null || value.isNull() || value.isHostObject() || value.isProxyObject() || !value.hasMembers()) {
            return null;
        }
        Method factory;
        try {
            Value pythonClass = value.getMetaObject();
            if (pythonClass == null || !pythonClass.hasMembers() || isOwnPythonClass(pythonClass, declaredType, value.getContext())) {
                return null;
            }
            String qualifiedName = stringMember(pythonClass, "__qualname__");
            if (qualifiedName == null || qualifiedName.contains("<locals>")) {
                return null;
            }
            String moduleName = stringMember(pythonClass, "__module__");
            String key = moduleName == null ? qualifiedName : moduleName + '.' + qualifiedName;
            factory = SUBCLASS_FACTORIES.get(declaredType)
                .computeIfAbsent(key, ignored -> Optional.ofNullable(findSubclassFactory(declaredType, moduleName, qualifiedName)))
                .orElse(null);
        } catch (RuntimeException e) {
            // a value whose class cannot be inspected is wrapped as the declared type
            return null;
        }
        if (factory == null) {
            return null;
        }
        try {
            return declaredType.cast(factory.invoke(null, value));
        } catch (IllegalAccessException e) {
            throw wrapFailure(factory, e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw wrapFailure(factory, cause);
        }
    }

    private static IllegalStateException wrapFailure(Method factory, Throwable cause) {
        String message = "Cannot wrap Python value as [%s]: %s".formatted(factory.getDeclaringClass().getName(), cause.getMessage());
        return new IllegalStateException(message, cause);
    }

    /**
     * Whether a Python class is the one the declared wrapper type is generated for: the common case of an
     * object of exactly the declared type, answered without reading the class's name members. The class
     * is looked up in the per-context class cache only; a class the runtime never resolved in the context
     * is compared by name instead.
     */
    private static boolean isOwnPythonClass(Value pythonClass, Class<?> declaredType, Context context) {
        Optional<OwnPythonClass> own = OWN_PYTHON_CLASSES.get(declaredType);
        if (own.isEmpty()) {
            return false;
        }
        Value ownClass = PythonContextRegistry.state(context).classes.get(own.get().cacheKey());
        return ownClass != null && ownClass.equals(pythonClass);
    }

    /**
     * The {@code fromPolyglotValue} factory of the generated wrapper of a Python class, when that wrapper is
     * a proper subtype of the declared type. A Python class {@code C} of the module {@code a.b.m} is
     * generated as {@code a.b.C} (a nested class {@code O.I} as {@code a.b.O$I}); a class of a source-root
     * module has the default package, and a subclass is also looked up next to the declared type. A
     * candidate is accepted only when its {@code PythonClass} annotation names the object's class: the
     * root name of the qualified name, in the package of the module (or the module itself, for a class of
     * a package initializer; {@code python} for a top-level module), so a same-named class of another
     * module is not mistaken for it.
     */
    private static @Nullable Method findSubclassFactory(Class<?> declaredType, @Nullable String moduleName, String qualifiedName) {
        String simpleName = qualifiedName.replace('.', '$');
        Set<String> candidates = new LinkedHashSet<>();
        if (moduleName != null && !moduleName.isBlank()) {
            int lastDot = moduleName.lastIndexOf('.');
            if (lastDot > 0) {
                candidates.add(moduleName.substring(0, lastDot) + '.' + simpleName);
            }
            candidates.add(moduleName + '.' + simpleName);
        }
        candidates.add(declaredType.getPackageName() + '.' + simpleName);
        candidates.add(TOP_LEVEL_PACKAGE + '.' + simpleName);
        ClassLoader classLoader = declaredType.getClassLoader();
        for (String candidate : candidates) {
            Class<?> type = null;
            try {
                type = Class.forName(candidate, false, classLoader);
            } catch (ClassNotFoundException | LinkageError e) {
                // no generated type under this name, try the next candidate
            }
            if (type != null && type != declaredType && declaredType.isAssignableFrom(type) && isGeneratedFor(type, moduleName, qualifiedName)) {
                try {
                    Method factory = type.getMethod(FROM_POLYGLOT_VALUE, Value.class);
                    // the factory must be the subclass's own: an inherited one is the declared type's, which
                    // would wrap the value as the declared type again
                    if (Modifier.isStatic(factory.getModifiers()) && factory.getDeclaringClass() == type) {
                        return factory;
                    }
                } catch (NoSuchMethodException e) {
                    // not a generated wrapper
                }
            }
        }
        return null;
    }

    /**
     * Whether a generated wrapper type is the one of the Python class with the given module and qualified
     * name, by its {@code PythonClass} annotation.
     */
    private static boolean isGeneratedFor(Class<?> type, @Nullable String moduleName, String qualifiedName) {
        Optional<OwnPythonClass> own = OWN_PYTHON_CLASSES.get(type);
        if (own.isEmpty()) {
            return false;
        }
        PythonClass annotation = own.get().annotation();
        int firstDot = qualifiedName.indexOf('.');
        String rootName = firstDot > 0 ? qualifiedName.substring(0, firstDot) : qualifiedName;
        if (!annotation.rootName().equals(rootName)) {
            return false;
        }
        String packageName = annotation.packageName();
        if (moduleName == null || moduleName.isBlank()) {
            return TOP_LEVEL_PACKAGE.equals(packageName);
        }
        int lastDot = moduleName.lastIndexOf('.');
        if (lastDot < 0) {
            return TOP_LEVEL_PACKAGE.equals(packageName) || moduleName.equals(packageName);
        }
        return moduleName.equals(packageName) || moduleName.substring(0, lastDot).equals(packageName);
    }

    /**
     * Return a value as {@link Object} so generated code can perform unchecked generic casts.
     *
     * @param <T> The target object type
     * @param value The value
     * @return The value as an object
     */
    @SuppressWarnings("unchecked")
    public static <T> @Nullable T asObject(@Nullable Object value) {
        return (T) value;
    }

    /**
     * Convert a GraalPy value to a general Java object while preserving host objects.
     *
     * @param value The source polyglot value
     * @return The converted object
     */
    public static @Nullable Object convertObject(@Nullable Value value) {
        return convertObjectValue(value, null);
    }

    /**
     * Unwraps a generated Python wrapper that crossed a polyglot boundary as a host or proxy object.
     *
     * @param value The source polyglot value
     * @param targetType The expected Java wrapper type
     * @return The existing host wrapper, or {@code null} when the value is not one
     */
    public static @Nullable Object unwrapHostObject(@Nullable Value value, Class<?> targetType) {
        return ValueCoercibles.hostObject(value, targetType);
    }

    /**
     * Convert a GraalPy Value representing a list to a Java List.
     * Recursively converts nested collections.
     *
     * @param graalValue the GraalPy Value (should be a list-like object)
     * @param elementType the expected element type for conversion
     * @param <T> the expected list element type
     * @return a Java List with converted elements
     */
    public static <T> @Nullable List<T> convertList(Value graalValue, Class<T> elementType) {
        if (isNone(graalValue)) {
            return null;
        }
        if (graalValue.isHostObject() && graalValue.asHostObject() instanceof List<?> list) {
            // a Java list that went through Python comes back as the same list, not a copy
            @SuppressWarnings("unchecked") List<T> host = (List<T>) list;
            return host;
        }
        // A failing element conversion is an error, not an empty result.
        return convertElements(graalValue, element -> convertValue(element, elementType));
    }

    /**
     * Convert a GraalPy Value representing a list using a generated element converter.
     *
     * @param graalValue the GraalPy Value (should be a list-like object)
     * @param converter the converter to apply to each element
     * @param <T> the expected list element type
     * @return a Java List with converted elements
     */
    public static <T> @Nullable List<T> convertList(Value graalValue, PolyglotValueConverter<T> converter) {
        if (isNone(graalValue)) {
            return null;
        }
        return convertElements(graalValue, converter::convert);
    }

    /**
     * The converter of an element that is itself a list, each of its elements converted to the element type.
     *
     * @param elementType the element type of the inner list
     * @param <T> the element type of the inner list
     * @return the converter
     */
    @SuppressWarnings({"NullAway", "DataFlowIssue"}) // a None element converts to null, which the nullable type argument admits
    public static <T> PolyglotValueConverter<@Nullable List<T>> listConverter(Class<T> elementType) {
        return value -> convertList(value, elementType);
    }

    /**
     * The converter of an element that is itself a list, each of its elements converted by a converter of
     * their own ({@code List<DayOfWeek>} in a {@code List<List<List<DayOfWeek>>>}); a Java list is kept.
     *
     * @param elementConverter the converter of the elements of the inner list
     * @param <T> the element type of the inner list
     * @return the converter
     */
    @SuppressWarnings({"NullAway", "DataFlowIssue"}) // a None element converts to null, which the nullable type argument admits
    public static <T> PolyglotValueConverter<@Nullable List<T>> listConverter(PolyglotValueConverter<T> elementConverter) {
        return value -> convertNestedList(value, elementConverter);
    }

    /**
     * The converter of an element that is itself a set, each of its elements converted to the element type.
     *
     * @param elementType the element type of the inner set
     * @param <T> the element type of the inner set
     * @return the converter
     */
    @SuppressWarnings({"NullAway", "DataFlowIssue"}) // a None element converts to null, which the nullable type argument admits
    public static <T> PolyglotValueConverter<@Nullable Set<T>> setConverter(Class<T> elementType) {
        return value -> convertSet(value, elementType);
    }

    /**
     * The converter of an element that is itself a map, its keys and values converted to their types.
     *
     * @param keyType the key type of the inner map
     * @param valueType the value type of the inner map
     * @param <K> the key type of the inner map
     * @param <V> the value type of the inner map
     * @return the converter
     */
    @SuppressWarnings({"NullAway", "DataFlowIssue"}) // a None element converts to null, which the nullable type argument admits
    public static <K, V> PolyglotValueConverter<@Nullable Map<K, V>> mapConverter(Class<K> keyType, Class<V> valueType) {
        return value -> convertMap(value, keyType, valueType);
    }

    /**
     * The converter of an element that is itself an optional, its value converted to the element type.
     *
     * @param elementType the element type of the inner optional
     * @param <T> the element type of the inner optional
     * @return the converter
     */
    public static <T> PolyglotValueConverter<Optional<T>> optionalConverter(Class<T> elementType) {
        return value -> convertOptional(value, elementType);
    }

    /**
     * Convert a GraalPy Value representing a list whose elements have type arguments of their own
     * ({@code List<List<DayOfWeek>>}), each element by a generated converter of the element type. A Java list
     * that went through Python comes back as the same list, as {@link #convertList(Value, Class)} returns it:
     * its elements are Java objects already.
     *
     * @param graalValue the GraalPy Value (should be a list-like object)
     * @param converter the converter to apply to each element of a Python list
     * @param <T> the expected list element type
     * @return the Java list itself, or a Java List with converted elements
     */
    public static <T> @Nullable List<T> convertNestedList(Value graalValue, PolyglotValueConverter<T> converter) {
        if (isNone(graalValue)) {
            return null;
        }
        if (graalValue.isHostObject() && graalValue.asHostObject() instanceof List<?> list) {
            @SuppressWarnings("unchecked") List<T> host = (List<T>) list;
            return host;
        }
        return convertElements(graalValue, converter::convert);
    }

    /**
     * Convert the elements of a Python container in one pass: sequences through the array protocol,
     * iterables (sets, dict views, generators) through the interop iterator, and objects that only
     * implement the sequence protocol through {@code __len__} and {@code __getitem__}.
     */
    private static <T> List<T> convertElements(Value container, Function<Value, T> converter) {
        return inConversion(conversion -> convertEachElement(container, converter));
    }

    private static <T> List<T> convertEachElement(Value container, Function<Value, T> converter) {
        if (container.hasArrayElements()) {
            long size = container.getArraySize();
            List<T> result = new ArrayList<>(Math.toIntExact(size));
            for (long i = 0; i < size; i++) {
                result.add(converter.apply(container.getArrayElement(i)));
            }
            return result;
        }
        if (container.hasIterator()) {
            List<T> result = new ArrayList<>();
            Value iterator = container.getIterator();
            while (iterator.hasIteratorNextElement()) {
                result.add(converter.apply(iterator.getIteratorNextElement()));
            }
            return result;
        }
        if (container.canInvokeMember(LEN) && container.canInvokeMember(GETITEM)) {
            long size = container.invokeMember(LEN).asLong();
            List<T> result = new ArrayList<>(Math.toIntExact(size));
            for (long i = 0; i < size; i++) {
                result.add(converter.apply(container.invokeMember(GETITEM, i)));
            }
            return result;
        }
        throw new IllegalArgumentException("Cannot convert Python value to a List: " + container);
    }

    /**
     * Convert a Java list that may contain GraalPy values using a generated element converter.
     *
     * @param list the source list
     * @param converter the converter to apply to GraalPy elements
     * @param <T> the expected list element type
     * @return a Java List with converted elements
     */
    @SuppressWarnings("unchecked")
    public static <T> @Nullable List<T> convertList(@Nullable List<?> list, PolyglotValueConverter<T> converter) {
        if (list == null) {
            return null;
        }
        List<T> result = new ArrayList<>(list.size());
        for (Object element : list) {
            if (element == null) {
                result.add(null);
            } else if (element instanceof Value value) {
                result.add(converter.convert(value));
            } else {
                result.add((T) element);
            }
        }
        return result;
    }

    /**
     * Convert a GraalPy Value representing a dict to a Java Map.
     * Recursively converts nested collections.
     *
     * @param graalValue the GraalPy Value (should be a dict-like object)
     * @param keyType the expected key type for conversion
     * @param valueType the expected value type for conversion
     * @param <K> the expected key type
     * @param <V> the expected value type
     * @return a Java Map with converted keys and values
     */
    public static <K, V> @Nullable Map<K, V> convertMap(Value graalValue, Class<K> keyType, Class<V> valueType) {
        if (isNone(graalValue)) {
            return null;
        }
        if (graalValue.isHostObject() && graalValue.asHostObject() instanceof Map<?, ?> map) {
            // a Java map that went through Python comes back as the same map, not a copy
            @SuppressWarnings("unchecked") Map<K, V> host = (Map<K, V>) map;
            return host;
        }
        return inConversion(conversion -> convertEntries(graalValue, keyType, valueType));
    }

    private static <K, V> Map<K, V> convertEntries(Value graalValue, Class<K> keyType, Class<V> valueType) {
        // a dict keeps the order its keys were inserted in
        Map<K, V> result = new LinkedHashMap<>();
        if (graalValue.hasHashEntries()) {
            Value entries = graalValue.getHashEntriesIterator();
            while (entries.hasIteratorNextElement()) {
                Value entry = entries.getIteratorNextElement();
                result.put(convertValue(entry.getArrayElement(0), keyType), convertValue(entry.getArrayElement(1), valueType));
            }
            return result;
        }
        if (!graalValue.canInvokeMember("keys")) {
            throw new IllegalArgumentException("Cannot convert Python value to a Map: " + graalValue);
        }
        Value keysValue = graalValue.invokeMember("keys");
        if (keysValue != null && keysValue.hasIterator()) {
            Value iterator = keysValue.getIterator();
            while (iterator.hasIteratorNextElement()) {
                Value nextValue = iterator.getIteratorNextElement();
                // A failing entry conversion is an error, not a dropped entry.
                result.put(convertValue(nextValue, keyType), convertValue(graalValue.invokeMember(GETITEM, nextValue), valueType));
            }
        }
        return result;
    }

    /**
     * Convert a GraalPy Value representing an Optional to a Java Optional.
     * Handles None -> Optional.empty() and value -> Optional.of(value)
     *
     * @param graalValue the GraalPy Value to convert
     * @param elementType the expected element type for conversion
     * @param <T> the expected optional element type
     * @return a Java Optional with the converted value or empty
     */
    public static <T> Optional<T> convertOptional(Value graalValue, Class<T> elementType) {
        if (isNone(graalValue)) {
            return Optional.empty();
        }
        if (graalValue.isHostObject()) {
            Object hostObject = graalValue.asHostObject();
            if (hostObject instanceof Optional<?> optional) {
                if (optional.isEmpty()) {
                    return Optional.empty();
                }
                Object optionalValue = optional.get();
                if (elementType.isInstance(optionalValue)) {
                    return Optional.of(elementType.cast(optionalValue));
                }
                if (optionalValue instanceof Value value) {
                    T convertedValue = convertValue(value, elementType);
                    return convertedValue == null ? Optional.empty() : Optional.of(convertedValue);
                }
            }
        }

        // Convert the value and wrap in Optional
        T convertedValue = convertValue(graalValue, elementType);
        if (convertedValue == null) {
            return Optional.empty();
        }

        return Optional.of(convertedValue);
    }

    /**
     * Convert a GraalPy Value representing a set to a Java Set.
     * Recursively converts nested collections.
     *
     * @param graalValue the GraalPy Value (should be a set-like object)
     * @param elementType the expected element type for conversion
     * @param <T> the expected set element type
     * @return a Java Set with converted elements
     */
    public static <T> @Nullable Set<T> convertSet(Value graalValue, Class<T> elementType) {
        // A custom Set implementation that doesn't create a new map would be better here.
        if (isNone(graalValue)) {
            return null;
        }

        if (graalValue.isHostObject() && graalValue.asHostObject() instanceof Set<?> hostSet) {
            // a Java set that went through Python comes back as the same set, not a copy
            @SuppressWarnings("unchecked") Set<T> host = (Set<T>) hostSet;
            return host;
        }
        if (!graalValue.hasIterator()) {
            throw new IllegalArgumentException("Cannot convert Python value to a Set: " + graalValue);
        }
        return inConversion(conversion -> {
            Set<@Nullable T> result = new HashSet<>();
            Value iterator = graalValue.getIterator();
            while (iterator.hasIteratorNextElement()) {
                // A failing element conversion is an error, not a dropped element.
                result.add(convertValue(iterator.getIteratorNextElement(), elementType));
            }
            return result;
        });
    }

    /**
     * Convert the Python result of a bridge of {@code <T> T[] m(T[] a, T[] b)} to a Java array. The type the caller
     * chose for {@code T} is erased, so the array must be one assignable to every {@code T[]} the caller may have
     * chosen: the runtime class of an array it passed is, as each of them is of its {@code T[]}. The arrays are
     * tried in order, and the first whose class holds every element wins: a {@code right} of class {@code Double[]}
     * Python returned as it is comes back a {@code Double[]}, which a caller choosing {@code Number} or
     * {@code Comparable<?>} assigns alike. Only when no argument's class holds the elements is the array of the
     * most specific class they share used.
     * <p>
     * A method returning an array it was given, as {@code return right} does, returns that very array (the pooled
     * call gives back the argument Python's copy was made of): it is returned as it is, its component type kept, so
     * a {@code Double[]} holding only {@code null} is not taken for the {@code Integer[]} beside it.
     *
     * @param value The Python result
     * @param erased The class of the erased array the bridge declares
     * @param arrays The arrays of the type variable the caller passed
     * @return The Java array, or {@code null} for {@code None}
     * @since 5.3.0
     */
    @UsedByGeneratedCode
    public static @Nullable Object convertGenericArray(Value value, Class<?> erased, @Nullable Object... arrays) {
        if (isNone(value)) {
            return null;
        }
        if (value.isHostObject()) {
            Object returned = value.asHostObject();
            for (Object array : arrays) {
                if (array != null && array == returned) {
                    return array;
                }
            }
        }
        for (Object array : arrays) {
            if (array == null) {
                continue;
            }
            try {
                return convertValue(value, array.getClass());
            } catch (ClassCastException e) {
                // an element the components of this array cannot hold: the next argument's class is tried
            }
        }
        return convertValue(value, commonArrayClass(erased, arrays));
    }

    /**
     * The array class of the most specific class the components of the arrays a caller passed share, for a result
     * none of their own classes holds: an {@code Integer[]} and a {@code Double[]} share {@code Number[]}.
     *
     * @param fallback The class of the erased array the bridge declares
     * @param arrays The arrays of the type variable the caller passed
     * @return The array class
     */
    static Class<?> commonArrayClass(Class<?> fallback, @Nullable Object... arrays) {
        Class<?> common = null;
        for (Object array : arrays) {
            if (array == null) {
                continue;
            }
            Class<?> arrayClass = array.getClass();
            if (common == null) {
                common = arrayClass;
                continue;
            }
            common = commonSuperclass(common, arrayClass);
            if (common == null) {
                return fallback;
            }
        }
        return common == null || !fallback.isAssignableFrom(common) ? fallback : common;
    }

    private static @Nullable Class<?> commonSuperclass(Class<?> first, Class<?> second) {
        if (first.isAssignableFrom(second)) {
            return first;
        }
        if (second.isAssignableFrom(first)) {
            return second;
        }
        if (first.isArray() && second.isArray()) {
            Class<?> component = commonSuperclass(first.getComponentType(), second.getComponentType());
            return component == null ? null : component.arrayType();
        }
        for (Class<?> candidate = first.getSuperclass(); candidate != null; candidate = candidate.getSuperclass()) {
            if (candidate.isAssignableFrom(second)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * The copy an array argument reaches Python as, as it was made, with the copies of the arrays nested in it, so
     * that what Python assigned to it, at any depth, can be written back to the array.
     *
     * @param array The array argument
     * @param passedCopy The value the argument reaches Python as
     * @param visited The copies made so far for the call, by array, so that an array reached twice (an array holding
     *                itself, or one the arguments share) has one
     * @return The copy, or {@code null} when the argument does not reach Python as a copy of it
     */
    static @Nullable ArrayCopy arrayCopy(Object array, @Nullable Object passedCopy, Map<Object, ArrayCopy> visited) {
        ArrayCopy seen = visited.get(array);
        if (seen != null) {
            return seen;
        }
        if (!(passedCopy instanceof @Nullable Object[] copy) || copy == array || !array.getClass().isArray()
            || Array.getLength(array) != copy.length) {
            return null;
        }
        // the nested bookkeeping only for an array holding arrays (not for a flat String[]); the copy is registered
        // before its nested arrays are visited, so one holding itself finds it
        @Nullable ArrayCopy[] nested = holdsArrays(array) ? new ArrayCopy[copy.length] : null;
        ArrayCopy arrayCopy = new ArrayCopy(array, copy, copy.clone(), nested);
        visited.put(array, arrayCopy);
        if (nested != null) {
            for (int i = 0; i < copy.length; i++) {
                Object element = Array.get(array, i);
                if (element != null && element.getClass().isArray()) {
                    nested[i] = arrayCopy(element, copy[i], visited);
                }
            }
        }
        return arrayCopy;
    }

    private static boolean holdsArrays(Object array) {
        if (array.getClass().getComponentType().isPrimitive()) {
            return false;
        }
        for (Object element : (Object[]) array) {
            if (element != null && element.getClass().isArray()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Writes what Python assigned to the copy an array argument reached Python as to the array, and what it
     * assigned to the copies of the arrays nested in it to those arrays, also when Python cleared or replaced the
     * slot holding one afterwards: the slots Python assigned, all of them
     * or, when one cannot be held by the component type of its array, none. A slot Python left as it was keeps the
     * element of the array, which the copy holds a conversion of (a nested {@code String[]} as an
     * {@code Object[]}).
     *
     * @param arrayCopy The copy of the array argument
     * @param allCopies The copies of every array argument of the call, so that a copy of another argument Python
     *                  assigned to a slot (as {@code right[0] = left[0]} does) is written as that argument's array,
     *                  and what Python assigned to that copy, or to any other argument's, reaches its array too
     * @return Whether the elements were written
     */
    static boolean writeElements(ArrayCopy arrayCopy, Iterable<ArrayCopy> allCopies) {
        Map<Object, Object> originals = new IdentityHashMap<>();
        for (ArrayCopy copy : allCopies) {
            recordOriginals(copy, originals);
        }
        List<ArrayWrite> writes = new ArrayList<>();
        Set<ArrayCopy> collected = Collections.newSetFromMap(new IdentityHashMap<>());
        if (!collectWrites(arrayCopy, originals, collected, writes)) {
            return false;
        }
        for (ArrayCopy copy : allCopies) {
            if (!collectWrites(copy, originals, collected, writes)) {
                return false;
            }
        }
        try {
            for (ArrayWrite write : writes) {
                Array.set(write.array(), write.index(), write.value());
            }
        } catch (IllegalArgumentException e) {
            return false;
        }
        return true;
    }

    /**
     * Maps each copy an array reached Python as, nested ones included, to that array, so that a copy Python
     * assigned to a slot (as {@code items[1] = items[0]} does) is written back as the array itself.
     */
    private static void recordOriginals(ArrayCopy arrayCopy, Map<Object, Object> originals) {
        if (originals.put(arrayCopy.copy(), arrayCopy.array()) != null) {
            return;
        }
        if (arrayCopy.nested() != null) {
            for (ArrayCopy nested : arrayCopy.nested()) {
                if (nested != null) {
                    recordOriginals(nested, originals);
                }
            }
        }
    }

    private static boolean collectWrites(ArrayCopy arrayCopy, Map<Object, Object> originals, Set<ArrayCopy> collected,
                                         List<ArrayWrite> writes) {
        if (!collected.add(arrayCopy)) {
            return true;
        }
        @Nullable Object[] copy = arrayCopy.copy();
        @Nullable Object[] made = arrayCopy.made();
        Class<?> componentType = arrayCopy.array().getClass().getComponentType();
        for (int i = 0; i < copy.length; i++) {
            // what Python assigned inside a nested array reaches it whatever the slot holds now: Python may have
            // cleared or replaced the slot after writing to it, and the caller may hold the array itself
            ArrayCopy nested = arrayCopy.nested() == null ? null : arrayCopy.nested()[i];
            if (nested != null && !collectWrites(nested, originals, collected, writes)) {
                return false;
            }
            @Nullable Object element = copy[i];
            if (element == made[i]) {
                continue;
            }
            Object original = element == null ? null : originals.get(element);
            if (original != null) {
                element = original;
            }
            if (element == null) {
                if (componentType.isPrimitive()) {
                    return false;
                }
            } else if (!componentType.isInstance(element)) {
                try {
                    element = convertValue(Value.asValue(element), componentType);
                } catch (ClassCastException | IllegalArgumentException e) {
                    return false;
                }
                if (element == null ? componentType.isPrimitive() : !componentType.isPrimitive() && !componentType.isInstance(element)) {
                    return false;
                }
            }
            writes.add(new ArrayWrite(arrayCopy.array(), i, element));
        }
        return true;
    }

    /**
     * Generic value conversion method that handles primitives and recursively converts collections.
     * <p>
     * The attempts run in this order, and the order matters: a host object that is a
     * {@link ValueCoercible} proxy is unwrapped first (a generated wrapper that went through Python
     * must come back as the same Java object, not a copy); a host object of the target type is
     * returned as is; a Java enum target is resolved from the Python enum's name or value; a mapped
     * wrapper type ({@link TargetTypeMapping}) is resolved through the wrapper registry; and only
     * then does {@link Value#as(Class)} run, which handles primitives, strings and the collection
     * types by GraalPy's own rules.
     *
     * @param value The source polyglot value
     * @param targetType The target Java type
     * @param <T> The target type
     * @return The converted value or {@code null}
     */
    @SuppressWarnings("unchecked")
    public static <T> @Nullable T convertValue(Value value, Class<T> targetType) {
        if (isNone(value)) {
            return null;
        }

        if (value.isHostObject()) {
            Object hostObject = value.asHostObject();
            if (hostObject instanceof ProxyObject proxyObject) {
                T converted = convertValueCoercibleProxy(proxyObject, targetType);
                if (converted != null) {
                    return converted;
                }
            }
            if (targetType.isInstance(hostObject)) {
                return targetType.cast(hostObject);
            }
            if (hostObject instanceof Optional<?>) {
                // a Java Optional where its content is expected (a route hinted -> Book | None that returns
                // findById(...)) is its value, or null when it is empty, as Micronaut reads one a Java route returns
                Value content = optionalContent(value);
                return content == null ? null : convertValue(content, targetType);
            }
        }
        if (targetType == String.class) {
            return (T) (value.isString() ? value.asString() : value.as(String.class));
        }
        // before the final java.* fast path: a JDK enum such as DayOfWeek is final too
        if (targetType.isEnum()) {
            T enumValue = convertEnumValue(value, targetType);
            if (enumValue != null) {
                return enumValue;
            }
        }
        if (targetType.isPrimitive() || isStandardNonWrapperTarget(targetType)) {
            return value.as(targetType);
        }
        if (!isPlainContainerInterface(targetType)) {
            T mappedWrapper = convertMappedWrapper(value, targetType);
            if (mappedWrapper != null) {
                return mappedWrapper;
            }
        }
        Object container = convertNestedContainer(value, targetType);
        if (container != null) {
            return (T) container;
        }
        return value.as(targetType);
    }

    private static boolean isPlainContainerInterface(Class<?> targetType) {
        return targetType == List.class || targetType == Set.class || targetType == Map.class
            || targetType == Collection.class || targetType == Iterable.class;
    }

    private static boolean isStandardNonWrapperTarget(Class<?> targetType) {
        return targetType != Object.class
            && Modifier.isFinal(targetType.getModifiers())
            && targetType.getPackageName().startsWith("java.")
            && !ValueCoercible.class.isAssignableFrom(targetType)
            && !ProxyObject.class.isAssignableFrom(targetType);
    }

    /**
     * Convert a Python container whose element types are unknown (the element of a {@code list[list[int]]}
     * attribute reaches this method as a plain {@link List}) to a Java collection with value semantics, so two
     * conversions of equal Python data are equal. {@link Value#as(Class)} would return a view of the Python object
     * that compares by identity, which breaks the generated {@code equals}/{@code hashCode} of the classes holding
     * such attributes. Nested containers are converted the same way; every other element is mapped by GraalPy.
     *
     * @param value The value
     * @param targetType The target type
     * @return The Java collection, or {@code null} when the target is not a plain collection type
     */
    private static @Nullable Object convertNestedContainer(Value value, Class<?> targetType) {
        if (value.isHostObject() || value.isString() || value.isNull()) {
            return null;
        }
        if ((targetType == List.class || targetType == Collection.class || targetType == Iterable.class) && value.hasArrayElements()) {
            return convertElements(value, PythonConversion::convertNestedElement);
        }
        if (targetType == Set.class && value.hasIterator() && !value.hasArrayElements()) {
            Set<@Nullable Object> result = new HashSet<>();
            Value iterator = value.getIterator();
            while (iterator.hasIteratorNextElement()) {
                result.add(convertNestedElement(iterator.getIteratorNextElement()));
            }
            return result;
        }
        if (targetType == Map.class && value.hasHashEntries()) {
            Map<@Nullable Object, @Nullable Object> result = new LinkedHashMap<>();
            Value entries = value.getHashEntriesIterator();
            while (entries.hasIteratorNextElement()) {
                Value entry = entries.getIteratorNextElement();
                result.put(convertNestedElement(entry.getArrayElement(0)), convertNestedElement(entry.getArrayElement(1)));
            }
            return result;
        }
        return null;
    }

    private static @Nullable Object convertNestedElement(Value element) {
        if (!element.isHostObject() && !element.isString() && !element.isNull()) {
            if (element.hasArrayElements()) {
                return convertNestedContainer(element, List.class);
            }
            if (element.hasHashEntries()) {
                return convertNestedContainer(element, Map.class);
            }
            if (isPythonSet(element)) {
                return convertNestedContainer(element, Set.class);
            }
        }
        return convertValue(element, Object.class);
    }

    private static boolean isPythonSet(Value value) {
        if (!value.hasIterator()) {
            return false;
        }
        Value metaObject = value.getMetaObject();
        return metaObject != null && isPythonSetType(metaObject, 0);
    }

    /**
     * Whether a Python type is {@code set} or {@code frozenset} or derives from one of them: the parents of
     * the type are walked, so a {@code set} subclass converts like a set.
     */
    private static boolean isPythonSetType(Value metaObject, int depth) {
        String typeName = metaObject.getMetaSimpleName();
        if ("set".equals(typeName) || "frozenset".equals(typeName)) {
            return true;
        }
        if (depth > MAX_META_PARENT_DEPTH || !metaObject.hasMetaParents()) {
            return false;
        }
        Value parents = metaObject.getMetaParents();
        for (long i = 0; i < parents.getArraySize(); i++) {
            if (isPythonSetType(parents.getArrayElement(i), depth + 1)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Convert a value returned to the HTTP layer (a response body, a publisher element, the data of a
     * server-sent event) to a Java object while keeping generated wrappers intact: a wrapper's host
     * object is returned rather than a Python view of it, so the response is serialised by its Java type.
     * A Python {@code dict}, {@code list}, {@code tuple} or {@code set} is copied into a
     * {@link LinkedHashMap}, {@link ArrayList} or {@link LinkedHashSet}, its elements converted the same
     * way, because the serializer reads the body after the Python call has returned, on another thread
     * and outside the context the call ran in: a live view would enter that context again, contend for
     * it with the request it serves next, fail once the context is closed, and show the changes Python
     * makes to the container afterwards. Every other value is converted with
     * {@link Value#as(Class) Value.as(Object.class)}, whatever GraalPy and the registered mappings map
     * it to (a standard library value to its Java counterpart, a bytes value to {@code byte[]}).
     *
     * @param rawBody The raw body: a polyglot value, a proxy, a polyglot view, or already a Java object
     * @return The Java object, or {@code null} for a null body
     * @throws IllegalArgumentException When a container contains itself
     */
    static @Nullable Object convertObjectResponseBody(@Nullable Object rawBody) {
        return convertObjectValue(rawBody, new HashSet<>());
    }

    /**
     * Whether an object is a view of a Python container (the {@code Map} or {@code List} GraalPy hands
     * Java for a {@code dict} or a {@code list} passed where Java takes an {@code Object}) rather than a
     * Java object.
     *
     * @param object The object
     * @return {@code true} for a polyglot view of a guest value
     */
    static boolean isGuestView(@Nullable Object object) {
        if (!(object instanceof Map<?, ?>) && !(object instanceof Iterable<?>)) {
            return false;
        }
        Value value = Value.asValue(object);
        return !value.isHostObject() && !value.isProxyObject();
    }

    /**
     * Converts a value as {@link #convertObject(Value)} does, copying the Python containers when asked to.
     *
     * @param raw The value to convert
     * @param copying The containers being copied, outermost first, or {@code null} to return views as
     *                {@link #convertObject(Value)} does
     */
    private static @Nullable Object convertObjectValue(@Nullable Object raw, @Nullable Set<Value> copying) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof ProxyObject proxyObject && proxyObject.hasMember(ValueCoercible.HOST_OBJECT_MEMBER)) {
            ValueCoercible host = ValueCoercibles.hostObject(proxyObject);
            if (host != null) {
                return host;
            }
        }
        if (raw instanceof Value value) {
            if (value.isHostObject()) {
                return convertObjectValue(value.asHostObject(), copying);
            }
            Object host = ValueCoercibles.hostObject(value, Object.class);
            if (host != null) {
                return host;
            }
            // the registered mappings first: a bytes value, a standard library value or a mapped
            // class becomes a Java object, and only what stays a view is copied
            Object mapped = value.as(Object.class);
            return copying != null && isGuestView(mapped) ? copyContainer(value, mapped, copying) : mapped;
        }
        if (copying != null && isGuestView(raw)) {
            return convertObjectValue(Value.asValue(raw), copying);
        }
        return raw;
    }

    private static Object copyContainer(Value value, Object view, Set<Value> copying) {
        boolean dict = value.hasHashEntries();
        boolean sequence = !dict && value.hasArrayElements();
        boolean set = !dict && !sequence && isPythonSet(value);
        if (!dict && !sequence && !set) {
            // a Python object that is no container: the view of its attributes, as before
            return view;
        }
        if (!copying.add(value)) {
            // serializing a container that contains itself would never end
            throw new IllegalArgumentException("Cannot convert a Python " + value.getMetaObject().getMetaSimpleName()
                + " that contains itself to a response body");
        }
        try {
            if (dict) {
                Map<@Nullable Object, @Nullable Object> result = new LinkedHashMap<>();
                Value entries = value.getHashEntriesIterator();
                while (entries.hasIteratorNextElement()) {
                    Value entry = entries.getIteratorNextElement();
                    result.put(convertObjectValue(entry.getArrayElement(0), copying), convertObjectValue(entry.getArrayElement(1), copying));
                }
                return result;
            }
            if (sequence) {
                long size = value.getArraySize();
                List<@Nullable Object> result = new ArrayList<>(Math.toIntExact(size));
                for (long i = 0; i < size; i++) {
                    result.add(convertObjectValue(value.getArrayElement(i), copying));
                }
                return result;
            }
            Set<@Nullable Object> result = new LinkedHashSet<>();
            Value iterator = value.getIterator();
            while (iterator.hasIteratorNextElement()) {
                result.add(convertObjectValue(iterator.getIteratorNextElement(), copying));
            }
            return result;
        } finally {
            copying.remove(value);
        }
    }

    /**
     * Resolve a value to a generated wrapper of the target type when the value is, or carries, one:
     * the host object behind a proxy, a host object that is a wrapper proxy, or the object GraalPy
     * maps the value to. Returns {@code null} when none applies so {@link #convertValue} can fall
     * back to {@link Value#as(Class)}; the interop exceptions caught are the ones GraalPy raises
     * when the value is not mappable to a Java object at all.
     *
     * @param value The value
     * @param targetType The wrapper type
     * @param <T> The wrapper type
     * @return The wrapper, or {@code null}
     */
    private static <T> @Nullable T convertMappedWrapper(Value value, Class<T> targetType) {
        try {
            // a generated wrapper, or the AOP proxy a Python scoped proxy stands in for
            Object host = ValueCoercibles.hostObject(value, targetType);
            if (host != null) {
                return targetType.cast(host);
            }
            if (value.isHostObject()) {
                Object hostObject = value.asHostObject();
                if (hostObject instanceof ProxyObject proxyObject) {
                    T converted = convertValueCoercibleProxy(proxyObject, targetType);
                    if (converted != null) {
                        return converted;
                    }
                }
            }
            Object mappedObject = value.as(Object.class);
            if (mappedObject instanceof ValueCoercible && targetType.isInstance(mappedObject)) {
                return targetType.cast(mappedObject);
            }
        } catch (ClassCastException | IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
            return null;
        }
        return null;
    }

    /**
     * Resolve a proxy that fronts a generated wrapper: the wrapper itself when it is of the target
     * type, otherwise a conversion of the wrapper's Python value (a wrapper of a subtype, say, being
     * converted to a supertype's wrapper).
     *
     * @param proxyObject The proxy
     * @param targetType The target type
     * @param <T> The target type
     * @return The converted value, or {@code null} when the proxy fronts no wrapper
     */
    static <T> @Nullable T convertValueCoercibleProxy(ProxyObject proxyObject, Class<T> targetType) {
        ValueCoercible host = ValueCoercibles.hostObject(proxyObject);
        if (host == null) {
            return null;
        }
        if (targetType.isInstance(host)) {
            return targetType.cast(host);
        }
        return convertValue(host.asPolyglotValue(), targetType);
    }

    /**
     * Convert a Python enum value to the string representation exposed by Python.
     *
     * @param value The Python enum value
     * @return The enum string value
     */
    @SuppressWarnings("unused")
    @UsedByGeneratedCode
    public static String enumStringValue(@Nullable Value value) {
        if (value == null) {
            return "null";
        }
        Value target = value;
        if (value.hasMembers() && value.hasMember(AnnotationMetadata.VALUE_MEMBER)) {
            target = value.getMember(AnnotationMetadata.VALUE_MEMBER);
        }
        if (isNone(target)) {
            return "null";
        }
        if (target.isString()) {
            return target.asString();
        }
        return target.toString();
    }

    /**
     * Resolve a Java enum constant from a Python enum member, a string, or anything whose string
     * form ends in the member name. The constant name is tried first; a constant whose
     * {@code toString()} matches is the fallback for enums that override it.
     *
     * @param value The Python value
     * @param targetType The target type
     * @param <T> The target type
     * @return The constant, or {@code null} when the target is not an enum or nothing matches
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> @Nullable T convertEnumValue(Value value, Class<T> targetType) {
        if (!targetType.isEnum()) {
            return null;
        }
        String enumName = enumName(value);
        if (enumName == null) {
            return null;
        }
        try {
            return (T) Enum.valueOf((Class) targetType.asSubclass(Enum.class), enumName);
        } catch (IllegalArgumentException e) {
            for (Enum<?> enumConstant : targetType.asSubclass(Enum.class).getEnumConstants()) {
                if (enumName.equals(enumConstant.toString())) {
                    return (T) enumConstant;
                }
            }
            return null;
        }
    }

    /**
     * The name to look a Java enum constant up by: the string itself, a Python enum member's
     * {@code name}, then its {@code value}, then the last segment of {@code str(value)}
     * ({@code Color.RED} gives {@code RED}).
     *
     * @param value The Python value
     * @return The candidate name, or {@code null}
     */
    private static @Nullable String enumName(Value value) {
        if (value.isString()) {
            return value.asString();
        }
        String memberName = enumMemberString(value, "name");
        if (memberName != null) {
            return memberName;
        }
        String memberValue = enumMemberString(value, "value");
        if (memberValue != null) {
            return memberValue;
        }
        String stringValue = value.toString();
        int lastDot = stringValue.lastIndexOf('.');
        if (lastDot > -1 && lastDot < stringValue.length() - 1) {
            return stringValue.substring(lastDot + 1);
        }
        return null;
    }

    /**
     * A member of a Python enum member as a string, or {@code null} when absent or {@code None}.
     *
     * @param value The Python enum member
     * @param memberName {@code name} or {@code value}
     * @return The member as a string, or {@code null}
     */
    private static @Nullable String enumMemberString(Value value, String memberName) {
        if (!value.hasMembers() || !value.hasMember(memberName)) {
            return null;
        }
        Value memberValue = value.getMember(memberName);
        if (isNone(memberValue)) {
            return null;
        }
        if (memberValue.isString()) {
            return memberValue.asString();
        }
        return memberValue.toString();
    }

    /**
     * The Python class a generated wrapper type is generated for.
     *
     * @param annotation The annotation of the wrapper type
     * @param cacheKey The key of the class in the per-context class cache
     */
    private record OwnPythonClass(PythonClass annotation, String cacheKey) {
    }

    /**
     * The wrappers of one conversion by Python object identity: polyglot values of the same guest
     * object are equal and hash alike through the interop identity of the object. Most conversions
     * wrap one object, which is kept apart so it costs no hashing.
     */
    private static final class ConvertedObjects {
        private @Nullable Value firstValue;
        private @Nullable Object firstWrapper;
        private @Nullable Map<Value, Object> wrappers;

        @Nullable Object get(Value value) {
            if (firstValue == null) {
                return null;
            }
            if (firstValue.equals(value)) {
                return firstWrapper;
            }
            return wrappers == null ? null : wrappers.get(value);
        }

        void put(Value value, Object wrapper) {
            if (firstValue == null) {
                firstValue = value;
                firstWrapper = wrapper;
            } else if (!firstValue.equals(value)) {
                if (wrappers == null) {
                    wrappers = new HashMap<>();
                }
                wrappers.putIfAbsent(value, wrapper);
            }
        }
    }

    /**
     * The copy an array argument reached Python as. Two copies are the same only when they are one object, as
     * there is one copy for each array: the arrays are compared and hashed by identity, not by content.
     *
     * @param array The array argument
     * @param copy The copy Python received
     * @param made The elements of the copy as it was made
     * @param nested The copies of the arrays nested in the array, by slot, or {@code null} for none
     */
    record ArrayCopy(Object array, @Nullable Object[] copy, @Nullable Object[] made, @Nullable ArrayCopy @Nullable [] nested) {

        @Override
        public boolean equals(@Nullable Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }

        @Override
        public String toString() {
            return "ArrayCopy[array=" + array.getClass().getTypeName() + ", length=" + copy.length + "]";
        }
    }

    private record ArrayWrite(Object array, int index, @Nullable Object value) {
    }
}
