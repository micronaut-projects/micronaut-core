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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.graal.Boxed;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;

import java.beans.Transient;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Generated Java wrapper for a Python object that can expose its underlying polyglot value.
 * <p>
 * Micronaut Python bridge classes implement this interface so Java code can keep a strongly typed
 * wrapper while GraalPy can still interact with the original Python object through
 * {@link ProxyObject}. The interface also defines Micronaut-specific proxy members used to recover
 * the generated host wrapper and to bridge generated JavaBean-style accessors back to Python
 * attributes.
 */
@SuppressWarnings({"checkstyle:InnerTypeLast", "checkstyle:MissingJavadocType"})
@Experimental
public interface ValueCoercible extends Boxed<Value>, ProxyObject {
    String HOST_OBJECT_MEMBER = "__micronaut_value_coercible_host__";
    String AS_POLYGLOT_VALUE_MEMBER = "asPolyglotValue";
    /**
     * The member the Python view of a wrapper reads its Python object from, as opposed to the public
     * {@link #AS_POLYGLOT_VALUE_MEMBER}, which always answers with the object of the wrapper itself.
     * <p>
     * The name is dunder-style so that Python does not mangle it inside the class body of the view,
     * and carries the {@link #RUNTIME_MEMBER_PREFIX} so that it stays out of member enumeration.
     */
    String PYTHON_OBJECT_MEMBER = "__micronaut_python_object__";
    /**
     * The accessors of the Java exception a generated exception wrapper exposes to Python.
     */
    List<String> THROWABLE_MEMBERS = List.of("getMessage", "getLocalizedMessage", "getCause", "getStackTrace", "getSuppressed");

    /** The prefix of the attributes the runtime stores on a Python object, hidden from member enumeration. */
    String RUNTIME_MEMBER_PREFIX = "__micronaut_";

    /**
     * Returns the wrapped Python value.
     * <p>
     * The returned value belongs to the runtime context that created this wrapper, except for
     * pooled wrappers where {@link PooledValueCoercible#asPolyglotValue(org.graalvm.polyglot.Context)}
     * can resolve an equivalent value for a specific event-loop context.
     * <p>
     * A generated wrapper that does not hold a Python object yet creates one on the first call, so
     * the value is never {@code null}: the default methods of this interface and the generated
     * accessors read it without a null check.
     *
     * @return The wrapped Python polyglot value.
     */
    @NonNull Value asPolyglotValue();

    /**
     * Unboxes this wrapper for Micronaut conversion infrastructure.
     *
     * @return The wrapped Python polyglot value.
     */
    @Override
    default Value $unbox() {
        return asPolyglotValue();
    }

    /**
     * Exposes the wrapped Python value as a polyglot proxy member.
     * <p>
     * Generated Python bridge classes implement {@link ProxyObject} through this interface so
     * GraalPy can read members from the underlying Python object. Three Micronaut-specific members
     * are handled before delegating to Python:
     * {@link #HOST_OBJECT_MEMBER} exposes a private host reference used to recover the generated
     * Java wrapper, {@link #AS_POLYGLOT_VALUE_MEMBER} exposes a zero-argument callable that
     * returns the wrapped {@link Value} of this wrapper, and {@link #PYTHON_OBJECT_MEMBER} the
     * callable the Python view of the wrapper reads, which answers with the object of the context
     * the caller runs in. JavaBean-style generated accessor aliases are resolved
     * after direct Python members, and a wrapper that is a {@link Throwable} exposes the
     * accessors of the Java exception ({@code getMessage()}, {@code getCause()}, ...), so a
     * Python exception handler reads the Java view of a Python exception that crossed Java.
     *
     * @param key The requested member name.
     * @return The member value, a generated accessor callable, the {@code None} of the caller's
     * context when the Python member is {@code None}, or {@code null} when no member is available.
     */
    @Override
    default @Nullable Object getMember(String key) {
        if (HOST_OBJECT_MEMBER.equals(key)) {
            return new HostObjectReference(this);
        }
        if (AS_POLYGLOT_VALUE_MEMBER.equals(key)) {
            return (ProxyExecutable) arguments -> {
                if (arguments.length != 0) {
                    throw new IllegalArgumentException("asPolyglotValue expects no arguments");
                }
                return asPolyglotValue();
            };
        }
        if (PYTHON_OBJECT_MEMBER.equals(key)) {
            return (ProxyExecutable) arguments -> {
                if (arguments.length != 0) {
                    throw new IllegalArgumentException(PYTHON_OBJECT_MEMBER + " expects no arguments");
                }
                return PythonCoercion.pythonObjectInCurrentContext(this);
            };
        }
        if (PythonHostMembers.isInstalledAccessorAlias(getClass(), key)) {
            // an accessor alias installed on the class of the object (see PythonHostMembers.accessorAliases)
            // is still answered by the wrapper, which keeps its Java fields in sync
            Object getter = generatedGetter(key);
            return getter != null ? getter : generatedSetter(key);
        }
        Value value = asPolyglotValue();
        // getMember answers null for a missing member: one interop call where hasMember made it two
        Value member = value.getMember(key);
        if (member != null) {
            if (member.isNull()) {
                return PythonCoercion.noneInEnteredContext();
            }
            // a coroutine of this object's context cannot be awaited on the loop of a caller in another one
            Object asyncMember = PythonContextRuntime.crossContextAsyncMember(value, key, member);
            return asyncMember != null ? asyncMember : PythonCoercion.memberInEnteredContext(member);
        }
        Object getter = generatedGetter(key);
        if (getter != null) {
            return getter;
        }
        Object throwableMember = throwableMember(key);
        if (throwableMember != null) {
            return throwableMember;
        }
        return generatedSetter(key);
    }

    /**
     * Returns member keys exposed by the wrapped Python object.
     * <p>
     * Micronaut-specific synthetic members are intentionally omitted from the returned key set so
     * Python-side enumeration reflects the user object's members.
     *
     * @return The wrapped Python member names as a {@code String[]}, or an empty array when the
     * wrapped value has no members.
     */
    @Override
    @Transient
    default Object getMemberKeys() {
        Value value = asPolyglotValue();
        Set<String> keys = new LinkedHashSet<>();
        if (value.hasMembers()) {
            for (String key : value.getMemberKeys()) {
                if (!key.startsWith(RUNTIME_MEMBER_PREFIX) && !PythonHostMembers.isInstalledAccessorAlias(getClass(), key)) {
                    keys.add(key);
                }
            }
        }
        if (this instanceof Throwable) {
            keys.addAll(THROWABLE_MEMBERS);
        }
        return keys.toArray(new String[0]);
    }

    /**
     * Tests whether a member is available through this proxy.
     * <p>
     * The check includes Micronaut's synthetic bridge members, direct members of the wrapped
     * Python object, and generated JavaBean accessor aliases for bridge classes that implement
     * {@link GeneratedPropertyMembers}.
     *
     * @param key The member name to test.
     * @return {@code true} when the member can be resolved.
     */
    @Override
    default boolean hasMember(String key) {
        return HOST_OBJECT_MEMBER.equals(key) ||
            AS_POLYGLOT_VALUE_MEMBER.equals(key) ||
            PYTHON_OBJECT_MEMBER.equals(key) ||
            asPolyglotValue().hasMember(key) ||
            throwableMember(key) != null ||
            (this instanceof GeneratedPropertyMembers generatedMembers &&
                (generatedMembers.micronautValueCoercibleGetterPropertyName(key) != null ||
                    generatedMembers.micronautValueCoercibleSetterPropertyName(key) != null));
    }

    /**
     * Build-time generated JavaBean accessor aliases for Python wrappers.
     * <p>
     * Only generated classes that need property aliases implement this contract. That keeps
     * the generic {@link ValueCoercible} path free of Java method/field reflection while still
     * preserving Python-side calls such as {@code getName()} for generated bean wrappers.
     */
    interface GeneratedPropertyMembers {
        /**
         * Resolves a generated JavaBean getter method name to the Python property it should read.
         * <p>
         * Generated wrappers use this for aliases such as {@code getName()} when the underlying
         * Python object only has a {@code name} attribute.
         *
         * @param key The requested proxy member name.
         * @return The Python property name, or {@code null} when the member is not a generated
         * getter alias.
         */
        @Transient
        @Nullable String micronautValueCoercibleGetterPropertyName(String key);

        /**
         * Resolves a generated JavaBean setter method name to the Python property it should write.
         * <p>
         * Generated wrappers use this for aliases such as {@code setName(value)} when the
         * underlying Python object only has a {@code name} attribute.
         *
         * @param key The requested proxy member name.
         * @return The Python property name, or {@code null} when the member is not a generated
         * setter alias.
         */
        @Transient
        @Nullable String micronautValueCoercibleSetterPropertyName(String key);

        /**
         * Gives generated wrappers a chance to handle an incoming member assignment directly.
         * <p>
         * Returning {@code true} means the assignment has been fully handled and the generic
         * {@link ValueCoercible#putMember(String, Value)} path must not write the member again.
         *
         * @param key The member being assigned.
         * @param value The incoming polyglot value.
         * @return {@code true} when the generated wrapper consumed the assignment.
         */
        @Transient
        default boolean micronautValueCoercibleSetMember(String key, Value value) {
            return false;
        }

        /**
         * Receives the value that was written to the wrapped Python object.
         * <p>
         * Generated wrappers use this hook to keep Java-side fields and remembered async members in
         * sync with Python-side property writes.
         *
         * @param key The Python property or member name that was written.
         * @param value The value now stored on the wrapped Python object.
         * @return {@code true} when the generated wrapper consumed the notification.
         */
        @Transient
        default boolean micronautValueCoerciblePutMember(String key, Value value) {
            return false;
        }

        /**
         * The Python attributes whose values the generated wrapper keeps in Java fields, which
         * {@link #micronautValueCoerciblePutMember(String, Value)} updates.
         * <p>
         * A generated bridge that hands the Python object of a wrapper to a Python method, rather
         * than the wrapper, reads the attributes the method reassigned back into the fields.
         * <p>
         * A wrapper generated before this method existed inherits the default, {@code null}: its
         * fields cannot be written back, so such a wrapper is still passed to Python methods as the
         * wrapper, whose attribute writes go through {@link ValueCoercible#putMember(String, Value)}.
         *
         * @return The attribute names, empty when the wrapper keeps no property fields, or
         * {@code null} when the wrapper was generated without them
         * @since 5.2.27
         */
        @Internal
        @Transient
        default String @Nullable [] micronautValueCoerciblePropertyNames() {
            return null;
        }
    }

    /**
     * The Java base class members of a generated class that extends a Java class.
     * <p>
     * The Python object of such a class has the Java base stripped from its bases: the generated
     * Java class is the only instance of the base. A Python call of an inherited method
     * ({@code self.baseMethod(...)}, {@code super().baseMethod(...)}) reaches the base implementation
     * through this contract, which the generated class implements with a non-virtual call for every
     * accessible instance method of the base.
     */
    interface JavaBaseMembers {
        /**
         * Invokes a method of the Java base class on this instance, bypassing a Python override.
         *
         * @param name The Java method name
         * @param arguments The Python arguments
         * @return The result, or {@code null} for a void method
         * @throws Exception The checked exception the base method declares
         */
        @SuppressWarnings("java:S112") // the base method may declare any checked exception
        @Transient
        @Nullable Object micronautInvokeJavaBaseMethod(String name, List<Value> arguments) throws Exception;
    }

    private @Nullable Object generatedGetter(String key) {
        if (!(this instanceof GeneratedPropertyMembers generatedMembers)) {
            return null;
        }
        String propertyName = generatedMembers.micronautValueCoercibleGetterPropertyName(key);
        if (propertyName == null) {
            return null;
        }
        return (ProxyExecutable) arguments -> {
            if (arguments.length != 0) {
                throw new IllegalArgumentException("Getter [" + key + "] expects no arguments");
            }
            Value member = asPolyglotValue().getMember(propertyName);
            if (PythonConversion.isNone(member)) {
                return PythonCoercion.noneInEnteredContext();
            }
            return PythonCoercion.memberInEnteredContext(member);
        };
    }

    /**
     * The accessors of a generated exception wrapper, for Python code that handles the exception
     * after it crossed Java and reads it the Java way. A generated accessor alias of a Python
     * attribute ({@code getMessage} for a {@code message} attribute) is resolved first, by
     * {@link #getMember(String)}, and takes precedence over the accessor of the Java exception.
     */
    private @Nullable Object throwableMember(String key) {
        if (!(this instanceof Throwable throwable)) {
            return null;
        }
        return switch (key) {
            case "getMessage" -> (ProxyExecutable) arguments -> throwable.getMessage();
            case "getLocalizedMessage" -> (ProxyExecutable) arguments -> throwable.getLocalizedMessage();
            case "getCause" -> (ProxyExecutable) arguments -> throwable.getCause();
            case "getStackTrace" -> (ProxyExecutable) arguments -> throwable.getStackTrace();
            // without Truffle's guest stack trace, which is not an exception the application suppressed
            case "getSuppressed" -> (ProxyExecutable) arguments -> PythonExceptions.suppressed(throwable);
            default -> null;
        };
    }

    private @Nullable Object generatedSetter(String key) {
        if (!(this instanceof GeneratedPropertyMembers generatedMembers)) {
            return null;
        }
        String propertyName = generatedMembers.micronautValueCoercibleSetterPropertyName(key);
        if (propertyName == null) {
            return null;
        }
        return (ProxyExecutable) arguments -> {
            if (arguments.length != 1) {
                throw new IllegalArgumentException("Setter [" + key + "] expects one argument");
            }
            Value target = asPolyglotValue();
            Value value = arguments[0];
            if (!generatedMembers.micronautValueCoercibleSetMember(key, value)) {
                if (PythonConversion.isNone(value)) {
                    target.putMember(propertyName, PythonContextRuntime.none(target.getContext()));
                } else {
                    target.putMember(propertyName, value);
                }
            }
            generatedMembers.micronautValueCoerciblePutMember(propertyName, target.getMember(propertyName));
            return null;
        };
    }

    /**
     * Writes a member to the wrapped Python object.
     * <p>
     * Python {@code None} is written as the {@code None} of the target context. Host objects that are themselves
     * {@link ValueCoercible} instances are unwrapped to their Python value before assignment, and
     * {@link PooledValueCoercible} instances are resolved in the target Python context so pooled
     * event-loop objects are not mixed between contexts.
     *
     * @param key The Python member name to write.
     * @param value The incoming polyglot value.
     */
    @Override
    default void putMember(String key, Value value) {
        if (this instanceof GeneratedPropertyMembers generatedMembers
            && generatedMembers.micronautValueCoercibleSetMember(key, value)) {
            return;
        }
        Value target = asPolyglotValue();
        Object member = value;
        if (PythonConversion.isNone(value)) {
            member = PythonContextRuntime.none(target.getContext());
        } else if (value.isHostObject()) {
            Object hostObject = value.asHostObject();
            if (hostObject instanceof PooledValueCoercible pooledValueCoercible) {
                member = pooledValueCoercible.asPolyglotValue(target.getContext());
            } else if (hostObject instanceof ValueCoercible valueCoercible) {
                member = valueCoercible.asPolyglotValue();
            }
        }
        target.putMember(key, member);
        if (this instanceof GeneratedPropertyMembers generatedMembers && target.hasMember(key)) {
            generatedMembers.micronautValueCoerciblePutMember(key, target.getMember(key));
        }
    }

    /**
     * Private host reference exposed through {@link #HOST_OBJECT_MEMBER}.
     * <p>
     * GraalPy can box proxy members as host objects, and this record gives Micronaut a stable
     * marker that distinguishes an intentional bridge back-reference from ordinary user members.
     * A Python scoped proxy exposes the AOP proxy it stands in for the same way, so the proxy
     * rather than the bean it currently resolves to is what returns to Java.
     *
     * @param value The generated Java wrapper behind the Python proxy, or the AOP proxy behind a
     *              Python scoped proxy.
     */
    record HostObjectReference(Object value) {
    }
}
