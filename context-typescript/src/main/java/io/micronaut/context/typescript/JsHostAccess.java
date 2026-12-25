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

import io.micronaut.context.polyglot.TargetTypeMapping;
import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Builds the GraalVM {@link HostAccess} configuration shared by the event loops of an engine, including target type
 * mappings for TypeScript classes, collections, bytes, async iterables, and errors.
 */
@Internal
final class JsHostAccess {

    private static final String PROTOTYPE = "prototype";
    // Reactor gives its publishers a method named `then`, which takes another publisher. JavaScript takes any object
    // with a callable `then` for a promise and calls it with two functions, so that awaiting a Mono, or returning a
    // Flux from an async function, fails on the number of arguments. The method is therefore kept from JavaScript, which
    // awaits a Mono and iterates a Flux.
    private static final Set<String> THENABLE_TYPES = Set.of("reactor.core.publisher.Mono", "reactor.core.publisher.Flux");

    private JsHostAccess() {
    }

    /**
     * Builds the host access of the event loops of an engine.
     *
     * @param mappings How a JavaScript object handed to a Java method becomes the Java type the method declares
     * @return The host access, to create every event loop of the engine with
     */
    static HostAccess hostAccess(Collection<? extends TargetTypeMapping<?>> mappings) {
        return hostAccess(mappings, List.of());
    }

    /**
     * Builds the host access of the event loops of an engine.
     *
     * @param mappings How a JavaScript object handed to a Java method becomes the Java type the method declares
     * @param functions The functional interfaces that a function is handed to, beside those of the JDK
     * @return The host access, to create every event loop of the engine with
     */
    @SuppressWarnings("unchecked")
    static HostAccess hostAccess(Collection<? extends TargetTypeMapping<?>> mappings, Collection<? extends JsFunctionTypes> functions) {
        HostAccess.Builder builder = HostAccess.newBuilder(HostAccess.ALL);
        List<JsClassMapping<?>> classes = new ArrayList<>();
        JsFunctions.register(builder, functions, value -> classOf(classes, value) != null);
        builder.allowPublicAccess(member -> !member.getName().equals("then") || !THENABLE_TYPES.contains(member.getDeclaringClass().getName()));
        for (TargetTypeMapping<?> mapping : mappings) {
            register(builder, mapping);
            if (mapping instanceof JsClassMapping<?> known) {
                classes.add(known);
            }
        }
        // Where a Java method declares no more than Object, a generic one for example, or the body of a response:
        // - an object of a data class is the Java type of that class, and not a view of the JavaScript object: what
        //   crosses is a copy, here as everywhere;
        // - a class that has a Java type, and an annotation, is that type, as where a Java method takes a class: a
        //   library takes a class or an object as one parameter, new CommandLine(Command);
        // - what an async generator returns is a publisher, as it is where a method of a class returns it:
        //   HttpResponse.ok(lines());
        // - what has no class is a copy: a plain object and a Map as a map, a Uint8Array as a byte[], any other array
        //   as a list, each with what it holds copied the same way. A view of the JavaScript object would be good on
        //   this thread only, and only until the loop goes on.
        // - anything else arrives as the engine hands it over.
        // One mapping decides, in that order: the engine checks every mapping that targets Object for each
        // value of JavaScript handed to such a parameter, converting it for each, and a string or a Java object is
        // turned away by its first question.
        builder.targetTypeMapping(Value.class, Object.class, value -> objectPlan(classes, value) != ObjectPlan.NONE, value -> switch (objectPlan(classes, value)) {
            case DATA -> Objects.requireNonNull(classMapping(classes, value)).convert(value);
            case CLASS -> classOf(classes, value);
            case PUBLISHER -> JsFunctions.iterated(Objects.requireNonNull(JsEventLoop.current()), value);
            case COPY -> JsConversions.ANY.convert(value);
            case NONE -> value;
        });
        // A class of TypeScript that has a Java type is that type where a Java method takes a class, as the type of a
        // body: client.exchange(request, Person); and an annotation is its Java type, as annotation metadata is asked
        // for the value of one: metadata.stringValue(Named). One mapping again, for the same reason.
        builder.targetTypeMapping(Value.class, Class.class,
            value -> classOf(classes, value) != null, value -> classOf(classes, value));
        // A collection of JavaScript is copied where a Java method takes a collection, with what it holds converted as
        // where it takes an Object: an array, or what can be iterated, as a list or a set, and a Map or a plain object
        // as a map. The
        // engine would hand over a view, good on this thread only, which a Set and a Map are not even that. A collection
        // of Java that TypeScript was handed with its data as objects of JavaScript goes back with the Java objects.
        for (Class<?> listed : List.of(List.class, Collection.class, Iterable.class)) {
            builder.targetTypeMapping(Value.class, (Class<Object>) listed, value -> isIterated(value) || JsConversions.isHeldForJs(value, listed),
                value -> value.isHostObject() ? JsConversions.ANY.convert(value) : JsConversions.listOf(JsConversions.ANY).convert(value));
        }
        builder.targetTypeMapping(Value.class, Set.class, value -> isIterated(value) || JsConversions.isHeldForJs(value, Set.class), value -> JsConversions.setOf(JsConversions.ANY).convert(value));
        builder.targetTypeMapping(Value.class, Map.class,
            value -> JsConversions.isHeldForJs(value, Map.class) || isMapped(value),
            value -> JsConversions.mapOf(JsConversions.ANY, JsConversions.ANY).convert(value));
        // A number that a float cannot hold exactly, as 0.1, is the nearest one where no overload takes a double
        builder.targetTypeMapping(Double.class, Float.class, null, Double::floatValue, HostAccess.TargetMappingPrecedence.LOWEST);
        // A Uint8Array or an array of numbers is copied where a Java method takes bytes. The engine does so itself
        // for numbers a byte holds, and refuses the others: 200 is a byte of a Uint8Array, and -56 to Java.
        builder.targetTypeMapping(Value.class, byte[].class, value -> !value.isHostObject() && value.hasArrayElements(), JsHostAccess::toBytes);
        // What an async generator returns is a publisher where a Java method takes one
        builder.targetTypeMapping(Value.class, Publisher.class, JsHostAccess::isAsyncIterable, value -> JsFunctions.iterated(Objects.requireNonNull(JsEventLoop.current()), value));
        // An error of JavaScript is an exception where a Java method takes one, as the cause of another: the
        // exception of its class where the class has one, and otherwise the one a call that threw it ends with
        for (Class<?> thrown : List.of(Throwable.class, Exception.class, RuntimeException.class)) {
            builder.targetTypeMapping(Value.class, (Class<Object>) thrown, value -> !value.isHostObject() && value.isException(), value -> {
                JsClassMapping<?> mapping = isObject(value) ? classMapping(classes, value) : null;
                if (mapping != null && mapping.convert(value) instanceof Throwable known) {
                    return known;
                }
                JsError error = new JsError(value.toString());
                error.micronautThrown(value);
                return error;
            });
        }
        return builder.build();
    }

    /**
     * @param array An array of JavaScript
     * @return Whether each of its elements is one byte, as those of a Uint8Array and of a Buffer are
     */
    static boolean isBytes(Value array) {
        if (!array.hasMembers()) {
            return false;
        }
        Value width = array.getMember("BYTES_PER_ELEMENT");
        return width != null && width.fitsInInt() && width.asInt() == 1;
    }

    static byte[] toBytes(Value array) {
        byte[] bytes = new byte[Math.toIntExact(array.getArraySize())];
        // an array of bytes over a buffer, as a Uint8Array is, is read from the buffer in one piece: an element at a
        // time is a call into the context for each byte
        if (bytes.length > 16 && isBytes(array)) {
            Value buffer = array.getMember("buffer");
            Value offset = array.getMember("byteOffset");
            if (buffer != null && buffer.hasBufferElements() && offset != null && offset.fitsInLong()) {
                buffer.readBuffer(offset.asLong(), bytes, 0, bytes.length);
                return bytes;
            }
        }
        for (int i = 0; i < bytes.length; i++) {
            Value element = array.getArrayElement(i);
            if (!element.isNumber()) {
                throw new ClassCastException("An array that is given as bytes holds numbers: " + element + " at " + i);
            }
            bytes[i] = (byte) (element.fitsInInt() ? element.asInt() : (long) element.asDouble());
        }
        return bytes;
    }

    // The publisher of an object that for await can iterate, or null for any other value
    static @Nullable Publisher<?> publisher(Value value) {
        return isAsyncIterable(value) ? JsFunctions.iterated(Objects.requireNonNull(JsEventLoop.current()), value) : null;
    }

    // An object of JavaScript itself: not a Java object passing through, a function or an array. The TypeScript
    // compiler checked that it has the shape of the type it is handed to.
    static boolean isObject(Value value) {
        return value.hasMembers() && !value.isHostObject() && !value.isProxyObject() && !value.canExecute() && !value.hasArrayElements();
    }

    // A Map of JavaScript, or a plain object
    static boolean isMapped(Value value) {
        return !value.isHostObject() && !value.isProxyObject() && (value.hasHashEntries() || isObject(value) && !value.hasArrayElements() && JsConversions.isCopiedUntyped(value));
    }

    // An array of JavaScript, or what it can iterate that is no string, no Map and no object of Java
    static boolean isIterated(Value value) {
        return !value.isHostObject() && !value.isProxyObject() && !value.isString() && (value.hasArrayElements() || value.hasIterator() && !value.hasHashEntries());
    }

    private static ObjectPlan objectPlan(List<JsClassMapping<?>> classes, Value value) {
        // a string, a number, a boolean and null have no members; a Java object, a view of one and a function that is
        // no class of the application are handed over as they are
        if (JsConversions.isHeldForJs(value, Object.class)) {
            return ObjectPlan.COPY;
        }
        if (!value.hasMembers() || value.isHostObject() || value.isProxyObject()) {
            return ObjectPlan.NONE;
        }
        if (value.canExecute() || value.canInstantiate()) {
            return classOf(classes, value) != null && !isUnknownSubclass(classes, value) ? ObjectPlan.CLASS : ObjectPlan.NONE;
        }
        if (!classes.isEmpty() && !value.hasArrayElements() && classMapping(classes, value) != null) {
            return ObjectPlan.DATA;
        }
        if (isAsyncIterable(value)) {
            return ObjectPlan.PUBLISHER;
        }
        return JsConversions.isCopiedUntyped(value) ? ObjectPlan.COPY : ObjectPlan.NONE;
    }

    // An object of JavaScript that for await can iterate, on the loop that is handing it to Java
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    private static boolean isAsyncIterable(Value value) {
        JsEventLoop loop = JsEventLoop.current();
        return loop != null && !value.isHostObject() && value.hasMembers() && loop.isAsyncIterable(value);
    }

    // The Java type of a class of JavaScript or of an annotation, or null for any other value
    private static @Nullable Class<?> classOf(List<JsClassMapping<?>> classes, Value value) {
        if (value.isHostObject()) {
            return null;
        }
        Class<?> known = javaType(classes, value);
        return known != null ? known : annotationType(value);
    }

    // Whether a class has no Java type of its own, but extends one that has: a class a function declares, for example.
    // An object of its superclass is of the same Java type.
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    private static boolean isUnknownSubclass(List<JsClassMapping<?>> classes, Value type) {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null || !type.canInstantiate() || !type.hasMember(PROTOTYPE) || !type.getMember(PROTOTYPE).hasMembers()) {
            return false;
        }
        Value prototype = type.getMember(PROTOTYPE);
        JsClassMapping<?> known = classMapping(classes, loop.objectOf(prototype));
        return known != null && known == classMapping(classes, loop.objectOf(loop.prototypeOf(prototype)));
    }

    // The Java type of an annotation, which is a function to JavaScript that knows it. Null for any other value, and
    // for an annotation whose type the application does not have.
    private static @Nullable Class<?> annotationType(Value value) {
        if (value.isHostObject() || !value.canExecute() || !value.hasMember(JsModuleFileSystem.JAVA_TYPE_MEMBER)) {
            return null;
        }
        try {
            Value type = value.getMember(JsModuleFileSystem.JAVA_TYPE_MEMBER);
            return type != null && type.isHostObject() && type.asHostObject() instanceof Class<?> known ? known : null;
        } catch (PolyglotException e) {
            return null;
        }
    }

    // The Java type of a class of JavaScript, if it has one: that of the mapping an object of the class is known by
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    private static @Nullable Class<?> javaType(List<JsClassMapping<?>> classes, Value type) {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null || type.isHostObject() || !type.canInstantiate() || !type.hasMember(PROTOTYPE)) {
            return null;
        }
        Value prototype = type.getMember(PROTOTYPE);
        if (!prototype.hasMembers()) {
            // a function can be given anything as its prototype
            return null;
        }
        // an object of the class that no constructor ran for, which is all a mapping asks about
        JsClassMapping<?> mapping = classMapping(classes, loop.objectOf(prototype));
        return mapping == null ? null : mapping.targetType();
    }

    // The mapping of the class an object is of, found once on each loop for each prototype. An object is of a class
    // where instanceof says so, which its prototype decides: a property named constructor says nothing, since
    // anything can be assigned to it.
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    private static @Nullable JsClassMapping<?> classMapping(List<JsClassMapping<?>> classes, Value value) {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            return null;
        }
        Value known = loop.classMappings();
        Value answer = known.execute(value);
        if (answer.isHostObject()) {
            return answer.asHostObject();
        }
        if (answer.isBoolean()) {
            return null;
        }
        // an object of a class is one of every class it extends: it is known by the most derived of them
        JsClassMapping<?> found = null;
        for (JsClassMapping<?> candidate : classes) {
            if ((found == null || found.targetType().isAssignableFrom(candidate.targetType())) && candidate.isInstance(value)) {
                found = candidate;
            }
        }
        known.executeVoid(value, found != null ? found : false);
        return found;
    }

    @SuppressWarnings("unchecked")
    private static <T> void register(HostAccess.Builder builder, TargetTypeMapping<T> mapping) {
        // Data is copied from whatever has the shape of its class. An object of a class that is not data is handed
        // to Java as itself, so only an object of that class will do.
        Predicate<Value> accepts = mapping instanceof JsClassMapping<T> known && JsBeanHolder.class.isAssignableFrom(mapping.targetType())
            ? value -> isObject(value) && known.isInstance(value)
            // the member of an enum is a string or a number, and the constant that went to JavaScript came as one
            : mapping instanceof JsEnumMapping<T> ? value -> value.isString() || value.isNumber()
            : JsHostAccess::isObject;
        builder.targetTypeMapping(Value.class, mapping.targetType(), accepts, mapping::convert);
        for (Class<?> assignable : mapping.assignableTargetTypes()) {
            builder.targetTypeMapping(Value.class, (Class<Object>) assignable, accepts, mapping::convert);
        }
    }

    // What a value of JavaScript becomes where Java declares no more than Object
    private enum ObjectPlan {
        DATA, CLASS, PUBLISHER, COPY, NONE
    }
}
