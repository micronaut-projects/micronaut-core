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

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.HttpStatus;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.http.MutableByteBodyHttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.body.stream.AvailableByteArrayBody;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.context.ApplicationContext;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * Tests for PythonConversion to verify generic type handling.
 *
 * @author Micronaut Team
 * @since 5.2.0
 */
class PythonConversionTest {

    private Context context;

    @BeforeEach
    void setUp() {
        // Create a GraalPy context for testing
        context = Context.newBuilder("python")
            .allowAllAccess(true)
            .build();
    }

    @AfterEach
    void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void aJavaNullAssignedToAnAttributeIsStoredAsTheNoneOfTheContext() {
        Value target = context.eval("python", "class Target: pass\nTarget()");
        PythonCoercion.putMember(target, "member", null);
        PythonCoercion.putMembers(target, new String[] {"element"}, new Object[] {null});
        PythonContextRuntime.setInstanceProperty(target, "property", null);
        // a plain assignment keeps the ForeignNone a Java null arrives as (which `is None` holds for)
        context.eval("python", "lambda target, values: setattr(target, 'plain', values[0])").execute(target, (Object) new Object[] {null});

        Value types = context.eval("python", "lambda target: ','.join(f'{n}:{type(getattr(target, n)).__name__}:{getattr(target, n) is None}' "
            + "for n in ('member', 'element', 'property', 'plain'))");
        assertEquals("member:NoneType:True,element:NoneType:True,property:NoneType:True,plain:ForeignNone:True",
            types.execute(target).asString());
    }

    @Test
    void testConvertListWithIntegers() {
        // Create a Python list with integers
        Value pythonList = context.eval("python", "[1, 2, 3, 4, 5]");

        // Test conversion with Integer type
        List<Integer> result = PythonConversion.convertList(pythonList, Integer.class);

        assertNotNull(result);
        assertEquals(5, result.size());
        assertEquals(List.of(1, 2, 3, 4, 5), result);
    }

    @Test
    void testConvertListWithStrings() {
        // Create a Python list with strings
        Value pythonList = context.eval("python", "['hello', 'world', 'test']");

        // Test conversion with String type
        List<String> result = PythonConversion.convertList(pythonList, String.class);

        assertNotNull(result);
        assertEquals(3, result.size());
        assertEquals(List.of("hello", "world", "test"), result);
    }

    @Test
    void convertsPublisherValuesWithGeneratedElementConverter() {
        Value pythonValue = context.eval("python", "'hello'");

        List<String> result = new java.util.ArrayList<>();
        PythonHttpConversion.convertPublisher(Publishers.just(pythonValue), Value::asString)
            .subscribe(new Subscriber<>() {
                @Override
                public void onSubscribe(Subscription subscription) {
                    subscription.request(1);
                }

                @Override
                public void onNext(String value) {
                    result.add(value);
                }

                @Override
                public void onError(Throwable throwable) {
                    throw new AssertionError(throwable);
                }

                @Override
                public void onComplete() {
                    // the result is asserted once the synchronous publisher has completed
                }
            });

        assertEquals(List.of("hello"), result);
    }

    @Test
    void testConvertPythonEnumValueToJavaEnum() {
        Value language = context.eval("python", """
            from enum import Enum

            class Language(Enum):
                GROOVY = "groovy"
                JAVA = "java"
                KOTLIN = "kotlin"

            Language.JAVA
            """);

        assertEquals(TestLanguage.JAVA, PythonConversion.convertValue(language, TestLanguage.class));
    }

    @Test
    void testConvertPythonEnumMemberToFinalJdkEnum() {
        Value day = context.eval("python", """
            from enum import Enum

            class Day(Enum):
                MONDAY = 1
                TUESDAY = 2

            Day.MONDAY
            """);

        assertEquals(DayOfWeek.MONDAY, PythonConversion.convertValue(day, DayOfWeek.class));
        assertEquals(DayOfWeek.TUESDAY, PythonConversion.convertValue(context.eval("python", "'TUESDAY'"), DayOfWeek.class));
    }

    @Test
    void testConvertPythonStringToJavaEnum() {
        Value language = context.eval("python", "'KOTLIN'");

        assertEquals(TestLanguage.KOTLIN, PythonConversion.convertValue(language, TestLanguage.class));
    }

    @Test
    void convertsPythonStandardLibraryValuesThroughHostAccess() {
        try (Context mappedContext = Context.newBuilder("python")
            .allowAllAccess(true)
            .allowHostAccess(new GraalPyHostAccessFactory().hostAccess(List.of()))
            .build()) {
            assertEquals(LocalDate.of(2026, 7, 21), mappedContext.eval("python", "__import__('datetime').date(2026, 7, 21)").as(LocalDate.class));
            assertEquals(LocalTime.of(12, 34, 56, 123_000_000), mappedContext.eval("python", "__import__('datetime').time(12, 34, 56, 123000)").as(LocalTime.class));
            assertEquals(LocalDateTime.of(2026, 7, 21, 12, 34, 56, 123_000_000), mappedContext.eval("python", "__import__('datetime').datetime(2026, 7, 21, 12, 34, 56, 123000)").as(LocalDateTime.class));
            assertEquals(Duration.ofSeconds(-1, 999_999_000), mappedContext.eval("python", "__import__('datetime').timedelta(microseconds=-1)").as(Duration.class));
            assertEquals(ZoneOffset.ofHoursMinutes(5, 30), mappedContext.eval("python", "__import__('datetime').timezone(__import__('datetime').timedelta(hours=5, minutes=30))").as(ZoneOffset.class));
            assertEquals(UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), mappedContext.eval("python", "__import__('uuid').UUID('123e4567-e89b-12d3-a456-426614174000')").as(UUID.class));
            Value awareTime = mappedContext.eval("python", "__import__('datetime').time(12, tzinfo=__import__('datetime').timezone.utc)");
            assertThrows(RuntimeException.class, () -> awareTime.as(LocalTime.class));
            Value customZone = mappedContext.eval("python", "type('CustomZone', (__import__('datetime').tzinfo,), {'utcoffset': lambda self, value: __import__('datetime').timedelta(hours=1)})()");
            assertThrows(RuntimeException.class, () -> customZone.as(ZoneOffset.class));
        }
    }

    /**
     * Python {@code bytes} reaching an erased {@code Object} parameter.
     * <p>
     * A generic Java API used with its type arguments erased, {@code RedisCommands<byte[], byte[]>} on a
     * raw-typed bean, takes {@code Object} parameters at the interop boundary. Only a declared
     * {@code byte[]} parameter had a mapping, so a Python {@code bytes} value arrived as a foreign
     * buffer and callers had to write {@code ByteBuffer.wrap(b"...").array()}.
     */
    @Test
    void pythonBytesReachAnErasedObjectParameterAsAByteArray() {
        try (Context mappedContext = Context.newBuilder("python")
            .allowAllAccess(true)
            .allowHostAccess(new GraalPyHostAccessFactory().hostAccess(List.of()))
            .build()) {
            var store = new ErasedStore<byte[], byte[]>();
            mappedContext.getBindings("python").putMember("store", store);

            mappedContext.eval("python", "store.set(b'key', bytearray(b'value'))");

            assertArrayEquals("key".getBytes(StandardCharsets.UTF_8), (byte[]) store.key());
            assertArrayEquals("value".getBytes(StandardCharsets.UTF_8), (byte[]) store.value());
        }
    }

    /**
     * A Python string keeps reaching an erased {@code Object} parameter as a string, and a Java
     * {@code byte[]} that went to Python comes back as the same array.
     */
    @Test
    void otherValuesKeepReachingAnErasedObjectParameterUnchanged() {
        try (Context mappedContext = Context.newBuilder("python")
            .allowAllAccess(true)
            .allowHostAccess(new GraalPyHostAccessFactory().hostAccess(List.of()))
            .build()) {
            var store = new ErasedStore<Object, Object>();
            byte[] payload = "payload".getBytes(StandardCharsets.UTF_8);
            mappedContext.getBindings("python").putMember("store", store);
            mappedContext.getBindings("python").putMember("payload", payload);

            mappedContext.eval("python", "store.set('key', payload)");

            assertEquals("key", store.key());
            assertSame(payload, store.value());
        }
    }

    @Test
    void convertsPythonStandardLibraryValuesForErasedParameters() {
        ErasedParameter parameter = new ErasedParameter();
        try (Context mappedContext = Context.newBuilder("python")
            .allowAllAccess(true)
            .allowHostAccess(new GraalPyHostAccessFactory().hostAccess(List.of()))
            .build()) {
            mappedContext.getBindings("python").putMember("parameter", parameter);
            mappedContext.eval("python", """
                import datetime
                import uuid

                parameter.accept(datetime.date(2026, 7, 21))
                parameter.accept(datetime.time(12, 34, 56, 123000))
                parameter.accept(datetime.datetime(2026, 7, 21, 12, 34, 56, 123000))
                parameter.accept(datetime.timedelta(microseconds=-1))
                parameter.accept(datetime.timezone(datetime.timedelta(hours=5, minutes=30)))
                parameter.accept(uuid.UUID('123e4567-e89b-12d3-a456-426614174000'))
                """);
        }

        assertEquals(
            List.of(
                LocalDate.of(2026, 7, 21),
                LocalTime.of(12, 34, 56, 123_000_000),
                LocalDateTime.of(2026, 7, 21, 12, 34, 56, 123_000_000),
                Duration.ofSeconds(-1, 999_999_000),
                ZoneOffset.ofHoursMinutes(5, 30),
                UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
            ),
            parameter.received()
        );
    }

    @Test
    void keepsAPythonValueWithoutAJavaCounterpartForAnErasedParameter() {
        ErasedParameter parameter = new ErasedParameter();
        try (Context mappedContext = Context.newBuilder("python")
            .allowAllAccess(true)
            .allowHostAccess(new GraalPyHostAccessFactory().hostAccess(List.of()))
            .build()) {
            mappedContext.getBindings("python").putMember("parameter", parameter);
            mappedContext.eval("python", """
                import datetime

                parameter.accept(datetime.time(12, tzinfo=datetime.timezone.utc))
                parameter.accept(datetime.timezone(datetime.timedelta(microseconds=1500)))
                parameter.accept(datetime.datetime(2026, 9, 24, 12, tzinfo=datetime.timezone(datetime.timedelta(microseconds=1500))))
                """);
        }

        // Asserting the exact type matters. A value the conversion cannot take has to keep the
        // mapping it would have had, which means the predicate must refuse it: refusing inside the
        // converter instead leaves the parameter holding a polyglot Value, because Truffle passes a
        // converter's result through once its predicate has said yes.
        assertEquals(3, parameter.received().size());
        for (Object received : parameter.received()) {
            assertFalse(received instanceof Value, "a refused value must not arrive as a polyglot Value");
            assertTrue(received instanceof Map, "a refused value keeps the default mapping: " + received.getClass());
        }
    }

    @Test
    void findsAnEntityByTheIdentifierReadBackFromIt() {
        UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        ErasedRepository<UUID> repository = new ErasedRepository<>();
        repository.save(id, "row");
        try (Context mappedContext = Context.newBuilder("python")
            .allowAllAccess(true)
            .allowHostAccess(new GraalPyHostAccessFactory().hostAccess(List.of()))
            .build()) {
            mappedContext.getBindings("python").putMember("repository", repository);
            // the identifier as Python sees it once it has been read back off an entity
            mappedContext.getBindings("python").putMember("id", PythonCoercion.coerceToContext(id, mappedContext));

            assertEquals("uuid.UUID", mappedContext.eval("python", "type(id).__module__ + '.' + type(id).__name__").asString());
            assertTrue(mappedContext.eval("python", "repository.existsById(id)").asBoolean());
            assertEquals("row", mappedContext.eval("python", "repository.findById(id).get()").asString());
        }
    }

    @Test
    void convertsMicronautJavaTypeFacadeToClassArgument() {
        try (Context mappedContext = Context.newBuilder("python")
            .allowAllAccess(true)
            .allowHostAccess(new GraalPyHostAccessFactory().hostAccess(List.of()))
            .build()) {
            Value result = mappedContext.eval("python", """
                import java

                class _MicronautJavaType:
                    def __init__(self, target, interface=False):
                        self._target = target
                        self._interface = interface

                    def _resolved(self):
                        if isinstance(self._target, str):
                            self._target = java.type(self._target)
                        return self._target

                    def __getattr__(self, name):
                        return getattr(self._resolved(), name)

                    def __call__(self, *args, **kwargs):
                        return self._resolved()(*args, **kwargs)

                ClassAcceptor = java.type("io.micronaut.context.python.PythonConversionTest$ClassAcceptor")
                ClassAcceptor.name(_MicronautJavaType(java.type("java.lang.String"), True))
                """);

            assertEquals("java.lang.String", result.asString());
        }
    }

    @Test
    void passesMicronautJavaTypeFacadeToApplicationContextFindBean() {
        try (ApplicationContext applicationContext = ApplicationContext.run();
             Context mappedContext = Context.newBuilder("python")
                 .allowAllAccess(true)
                 .allowHostAccess(new GraalPyHostAccessFactory().hostAccess(List.of()))
                 .build()) {
            mappedContext.getBindings("python").putMember("applicationContext", applicationContext);

            assertEquals(false, mappedContext.eval("python", """
                import java

                class _MicronautJavaType:
                    def __init__(self, target, interface=False):
                        self._target = target
                        self._interface = interface

                    def _resolved(self):
                        if isinstance(self._target, str):
                            self._target = java.type(self._target)
                        return self._target

                    def __getattr__(self, name):
                        return getattr(self._resolved(), name)

                applicationContext.findBean(_MicronautJavaType("java.lang.String", True)).isPresent()
                """).asBoolean());
        }
    }

    @Test
    void testInvokePythonMethodBindsClassDescriptorWhenAttributeShadowsMethod() {
        Value instance = context.eval("python", """
            class Example:
                def __init__(self):
                    self.currentDate = "field"
                    self.className = "field"
                    self.staticName = "field"

                def currentDate(self):
                    return "method:" + self.currentDate

                @classmethod
                def className(cls):
                    return cls.__name__

                @staticmethod
                def staticName():
                    return "static"

            Example()
            """);

        assertEquals("field", instance.getMember("currentDate").asString());
        assertEquals(
            "method:field",
            PythonInvocation.invokePythonMethod(instance, "currentDate", new Object[0]).asString()
        );
        assertEquals(
            "Example",
            PythonInvocation.invokePythonMethod(instance, "className", new Object[0]).asString()
        );
        assertEquals(
            "static",
            PythonInvocation.invokePythonMethod(instance, "staticName", new Object[0]).asString()
        );
    }

    @Test
    void testInvokePythonMethodUsesPythonOverrideOfJavaDefaultMethod() {
        Value instance = context.eval("python", """
            import java

            AsyncSender = java.type("io.micronaut.context.python.PythonConversionTest$AsyncSender")

            class Sender(AsyncSender):
                def sendAsync(self, email):
                    return "python:" + email

            Sender()
            """);

        assertEquals(
            "python:hello",
            PythonInvocation.invokePythonMethod(instance, "sendAsync", new Object[] {"hello"}).asString()
        );
    }

    @Test
    @Disabled("not yet implemented")
    void testConvertListWithMixedTypes() {
        // Create a Python list with mixed types
        Value pythonList = context.eval("python", "[1, 'hello', 2.5]");

        // Test conversion with Object type (should handle mixed types)
        List<Object> result = PythonConversion.convertList(pythonList, Object.class);

        assertNotNull(result);
        assertEquals(3, result.size());
        // The exact conversion depends on the convertValue implementation
        assertNotNull(result.get(0));
        assertNotNull(result.get(1));
        assertNotNull(result.get(2));
    }

    @Test
    void testConvertListEmpty() {
        // Create an empty Python list
        Value pythonList = context.eval("python", "[]");

        // Test conversion with Integer type
        List<Integer> result = PythonConversion.convertList(pythonList, Integer.class);

        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    void testConvertListNull() {
        // Test conversion with null value
        List<Integer> result = PythonConversion.convertList(null, Integer.class);

        assertNull(result);
    }

    @Test
    void testCoerceListNull() {
        assertNull(PythonCoercion.coerceList(null));
    }

    @Test
    void testCoerceMapNull() {
        assertNull(PythonCoercion.coerceMap(null));
    }

    @Test
    void testCoerceMapCoercesKeysAndValues() {
        Value pythonKey = context.eval("python", "object()");
        Value pythonValue = context.eval("python", "object()");
        ValueCoercible key = () -> pythonKey;
        ValueCoercible value = () -> pythonValue;
        Map<Object, Object> keyed = new java.util.LinkedHashMap<>();
        keyed.put(1, "one");
        keyed.put(key, value);
        keyed.put("none", null);

        Map<Object, Object> coerced = PythonCoercion.coerceMap(keyed);

        assertEquals(3, coerced.size());
        assertEquals("one", coerced.get(1));
        assertSame(pythonValue, coerced.get(pythonKey));
        assertTrue(coerced.containsKey("none"));
        assertNull(coerced.get("none"));
    }

    @Test
    void testConvertListPythonNone() {
        // Test conversion with Python None value
        Value none = context.eval("python", "lambda: None").execute();
        List<Integer> result = PythonConversion.convertList(none, Integer.class);

        assertNull(result);
    }

    @Test
    void testConvertMapWithStringKeysAndIntegerValues() {
        // Create a Python dict with string keys and integer values
        Value pythonDict = context.eval("python", "{'a': 1, 'b': 2, 'c': 3}");

        // Test conversion with String keys and Integer values
        Map<String, Integer> result = getValue(pythonDict);

        assertNotNull(result);
        assertEquals(3, result.size());
        assertEquals(1, result.get("a"));
        assertEquals(2, result.get("b"));
        assertEquals(3, result.get("c"));
    }

    Map<String, Integer> getValue(Value pythonDict) {
        return PythonConversion.convertMap(pythonDict, String.class, Integer.class);
    }

    @Test
    void testConvertMapWithIntegerKeysAndStringValues() {
        // Create a Python dict with integer keys and string values
        Value pythonDict = context.eval("python", "{1: 'one', 2: 'two', 3: 'three'}");

        // Test conversion with Integer keys and String values
        Map<Integer, String> result = PythonConversion.convertMap(pythonDict, Integer.class, String.class);

        assertNotNull(result);
        assertEquals(3, result.size());
        assertEquals("one", result.get(1));
        assertEquals("two", result.get(2));
        assertEquals("three", result.get(3));
    }

    @Test
    void testConvertMapEmpty() {
        // Create an empty Python dict
        Value pythonDict = context.eval("python", "{}");

        // Test conversion
        Map<String, Integer> result = PythonConversion.convertMap(pythonDict, String.class, Integer.class);

        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    void testConvertMapNull() {
        // Test conversion with null value
        Map<String, Integer> result = PythonConversion.convertMap(null, String.class, Integer.class);

        assertNull(result);
    }

    @Test
    void testConvertMapPythonNone() {
        // Test conversion with Python None value
        Map<String, Integer> result = PythonConversion.convertMap(context.eval("python", "lambda: None").execute(), String.class, Integer.class);

        assertNull(result);
    }

    @Test
    void testDeclaredTypeCoercionPreservesMapImplementingHostObject() {
        HostModel model = new HostModel();
        model.put("existing", "value");

        Object result = PythonCoercion.coerceToContext(model, context, HostModelInterface.class);

        assertSame(model, result);
    }

    @Test
    void testDeclaredTypeCoercionPreservesConcreteMapImplementingHostObject() {
        HostModel model = new HostModel();
        model.put("existing", "value");

        Object result = PythonCoercion.coerceToContext(model, context, HostModel.class);

        assertSame(model, result);
    }

    @Test
    void testDeclaredTypeCoercionPreservesObjectDeclaredMapImplementingHostObject() {
        HostModel model = new HostModel();
        model.put("existing", "value");

        Object result = PythonCoercion.coerceToContext(model, context, Object.class);

        assertSame(model, result);
    }

    @Test
    void aDictConvertsToAMapInTheOrderOfItsKeys() {
        Value dict = context.eval("python", "{'b': 1, 'a': 2, 'c': 3}");

        assertEquals(List.of("b", "a", "c"), new ArrayList<>(PythonConversion.convertMap(dict, String.class, Integer.class).keySet()));
        assertEquals(List.of("b", "a", "c"), new ArrayList<>(((Map<?, ?>) PythonConversion.convertValue(dict, Map.class)).keySet()));
    }

    @Test
    void aJavaMapCoercedToAContextKeepsTheOrderOfItsKeys() {
        Map<String, Integer> map = new LinkedHashMap<>();
        map.put("b", 1);
        map.put("a", 2);
        map.put("c", 3);

        Object result = PythonCoercion.coerceToContext(map, context);

        assertEquals(List.of("b", "a", "c"), new ArrayList<>(((Map<?, ?>) result).keySet()));
    }

    @Test
    void aCollectionOrIterableParameterIsCoercedAsAListParameterIs() {
        Value object = context.eval("python", "object()");
        Value isSame = context.eval("python", "lambda a, b: a is b");
        ValueCoercible wrapper = () -> object;
        List<Object> list = new ArrayList<>(List.of(wrapper));

        for (Class<?> declaredType : List.of(List.class, Collection.class, Iterable.class)) {
            Object result = PythonCoercion.coerceToContext(list, context, declaredType);
            // a list holding a Python object reaches Python as a native list of that object
            assertTrue(result instanceof Value coerced && coerced.hasArrayElements() && coerced.getArraySize() == 1
                    && isSame.execute(coerced.getArrayElement(0), object).asBoolean(),
                declaredType.getSimpleName() + ": " + result);
        }
        assertSame(list, PythonCoercion.coerceToContext(list, context, Object.class));
    }

    @Test
    void aPlainJdkCollectionForACollectionParameterIsCoercedAsAListIs() {
        Value object = context.eval("python", "object()");
        Value isSame = context.eval("python", "lambda a, b: a is b");
        ValueCoercible wrapper = () -> object;
        ArrayDeque<Object> deque = new ArrayDeque<>(List.of(wrapper));

        for (Class<?> declaredType : List.of(Collection.class, Iterable.class)) {
            Object result = PythonCoercion.coerceToContext(deque, context, declaredType);
            // a list holding a Python object reaches Python as a native list of that object
            assertTrue(result instanceof Value coerced && coerced.hasArrayElements() && coerced.getArraySize() == 1
                    && isSame.execute(coerced.getArrayElement(0), object).asBoolean(),
                declaredType.getSimpleName() + ": " + result);
        }
    }

    @Test
    void anAdvisedCollectionKeepsTheWrapperOfABeanOfAnotherContext() {
        try (Context other = Context.newBuilder("python").allowAllAccess(true).build()) {
            Value foreign = other.eval("python", "object()");
            ValueCoercible wrapper = () -> foreign;
            Value local = context.eval("python", "object()");
            ValueCoercible own = () -> local;

            Object list = PythonCoercion.coerceAdvisedValue(new ArrayList<>(List.of(wrapper, own)), context, null);
            assertTrue(list instanceof List<?> coerced && coerced.size() == 2 && coerced.get(0) == wrapper && coerced.get(1) == local,
                String.valueOf(list));
            Object nested = PythonCoercion.coerceAdvisedValue(List.of(List.of(wrapper)), context, List.class);
            assertTrue(nested instanceof List<?> outer && outer.get(0) instanceof List<?> inner && inner.get(0) == wrapper,
                String.valueOf(nested));
            Object map = PythonCoercion.coerceAdvisedValue(Map.of("key", wrapper), context, null);
            assertTrue(map instanceof Map<?, ?> coerced && coerced.get("key") == wrapper, String.valueOf(map));
            Object array = PythonCoercion.coerceAdvisedValue(new Object[] {wrapper}, context, null);
            assertTrue(array instanceof Object[] coerced && coerced[0] == wrapper, String.valueOf(array));
        }
    }

    @Test
    void testDeclaredTypeCoercionCopiesDeclaredMap() {
        HostModel model = new HostModel();
        model.put("existing", "value");

        Object result = PythonCoercion.coerceToContext(model, context, Map.class);

        assertTrue(result instanceof Map);
        assertEquals(Map.of("existing", "value"), result);
    }

    @Test
    void coerceToContextUsesPooledConversionForTargetContext() {
        Value targetValue = context.eval("python", "{'context': 'target'}");
        AtomicInteger noArgumentConversions = new AtomicInteger();
        AtomicInteger targetConversions = new AtomicInteger();
        PooledValueCoercible body = new PooledValueCoercible() {
            @Override
            public Value asPolyglotValue() {
                noArgumentConversions.incrementAndGet();
                throw new AssertionError("The primary-context conversion must not be used");
            }

            @Override
            public Value asPolyglotValue(Context targetContext) {
                assertSame(context, targetContext);
                targetConversions.incrementAndGet();
                return targetValue;
            }
        };

        assertSame(targetValue, PythonCoercion.coerceToContext(body, context));

        Object nested = PythonCoercion.coerceToContext(
            List.of(Map.of("bodies", new Object[] {body})),
            context
        );
        List<?> nestedList = (List<?>) nested;
        Map<?, ?> nestedMap = (Map<?, ?>) nestedList.getFirst();
        assertArrayEquals(new Object[] {targetValue}, (Object[]) nestedMap.get("bodies"));
        assertArrayEquals(
            new Object[] {1, 2, 3},
            (Object[]) PythonCoercion.coerceToContext(new int[] {1, 2, 3}, context, int[].class)
        );

        assertEquals(2, targetConversions.get());
        assertEquals(0, noArgumentConversions.get());
    }

    @Test
    void putMemberDefersPooledWrapperConversionToTargetContext() {
        try (Context targetContext = Context.newBuilder("python").allowAllAccess(true).build()) {
            Value target = targetContext.eval("python", "type('Parent', (), {})()");
            AtomicInteger noArgumentConversions = new AtomicInteger();
            AtomicInteger targetConversions = new AtomicInteger();
            PooledValueCoercible child = new PooledValueCoercible() {
                @Override
                public Value asPolyglotValue() {
                    noArgumentConversions.incrementAndGet();
                    return context.eval("python", "type('WrongContext', (), {})()");
                }

                @Override
                public Value asPolyglotValue(Context context) {
                    assertEquals(targetContext, context);
                    targetConversions.incrementAndGet();
                    return context.eval("python", "type('Child', (), {'name': 'target'})()");
                }
            };

            PythonCoercion.putMember(target, "child", PythonCoercion.coerceValue(child));

            assertEquals("target", target.getMember("child").getMember("name").asString());
            assertEquals(1, targetConversions.get());
            assertEquals(0, noArgumentConversions.get());
        }
    }

    @Test
    void coerceArgumentsPreservesPooledWrapperIdentity() {
        Value targetValue = context.eval("python", "type('Body', (), {})()");
        AtomicInteger reconstructions = new AtomicInteger();
        PooledValueCoercible body = new PooledValueCoercible() {
            @Override
            public Value asPolyglotValue() {
                throw new AssertionError("The primary-context conversion must not be used");
            }

            @Override
            public Value asPolyglotValue(Context targetContext) {
                return PythonCoercion.coercePooledValue(this, targetContext);
            }

            @Override
            public Value reconstructPolyglotValue(Context targetContext) {
                assertSame(context, targetContext);
                reconstructions.incrementAndGet();
                return targetValue;
            }
        };

        Object[] converted = PythonCoercion.coerceArgumentsToContext(context, new Object[] {body, body});

        assertSame(converted[0], converted[1]);
        assertEquals(1, reconstructions.get());
    }

    @Test
    void interopPrimitiveArgumentsUseFastPath() {
        Object[] arguments = {null, 1, true, "value"};

        assertSame(arguments, PythonCoercion.coerceArgumentsToContext(context, arguments));
        assertSame(arguments[3], PythonCoercion.coerceToContext(arguments[3], context));
        assertSame(arguments[3], PythonCoercion.coerceToContext(arguments[3], context, String.class));
    }

    @Test
    void pooledConversionSupportsCyclesAfterTargetAllocation() {
        PooledValueCoercible node = new PooledValueCoercible() {
            @Override
            public Value asPolyglotValue() {
                throw new AssertionError("The primary-context conversion must not be used");
            }

            @Override
            public Value asPolyglotValue(Context targetContext) {
                return PythonCoercion.coercePooledValue(this, targetContext);
            }

            @Override
            public Value reconstructPolyglotValue(Context targetContext) {
                Value target = targetContext.eval("python", "type('Node', (), {})()");
                PythonCoercion.rememberPooledValue(this, targetContext, target);
                PythonCoercion.putMember(target, "next", this);
                return target;
            }
        };

        Value converted = (Value) PythonCoercion.coerceToContext(node, context);
        context.getBindings("python").putMember("converted_node", converted);

        assertTrue(context.eval("python", "converted_node.next is converted_node").asBoolean());
    }

    @Test
    void nonReconstructibleWrapperFromAnotherContextFailsLoudly() {
        try (Context other = Context.newBuilder("python").allowAllAccess(true).build()) {
            ValueCoercible wrapper = () -> other.eval("python", "object()");

            IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> PythonCoercion.coerceToContext(wrapper, context)
            );

            assertTrue(exception.getMessage().contains("cannot be reconstructed in the target context"));
            Value foreignValue = other.eval("python", "object()");
            assertThrows(
                IllegalArgumentException.class,
                () -> PythonCoercion.coerceToContext(foreignValue, context)
            );
        }
    }

    @Test
    void testConvertHostOptional() {
        context.getBindings("python").putMember("optional", Optional.of("value"));

        Optional<String> result = PythonConversion.convertOptional(context.eval("python", "optional"), String.class);

        assertEquals(Optional.of("value"), result);
    }

    @Test
    void theContentOfAHostOptionalIsItsValueOrNull() {
        // the generated fromPolyglotValue of a class starts from it: a route hinted -> Book | None that returns a
        // repository's findById(...) answers as a Java route does
        context.getBindings("python").putMember("present", Optional.of(LocalDate.of(2026, 12, 11)));
        context.getBindings("python").putMember("empty", Optional.empty());
        context.getBindings("python").putMember("nested", Optional.of(Optional.of("value")));

        Value content = PythonConversion.optionalContent(context.eval("python", "present"));
        assertNotNull(content);
        assertEquals(LocalDate.of(2026, 12, 11), content.asHostObject());
        assertNull(PythonConversion.optionalContent(context.eval("python", "empty")));
        Value nested = PythonConversion.optionalContent(context.eval("python", "nested"));
        assertNotNull(nested);
        assertEquals("value", nested.asString());
        Value plain = context.eval("python", "'plain'");
        assertSame(plain, PythonConversion.optionalContent(plain));
    }

    @Test
    void aHostOptionalConvertedToAValueIsItself() {
        // the shared conversion does not read a host Optional: the caller gets it back
        for (Optional<?> optional : List.of(Optional.empty(), Optional.of("present"))) {
            Value source = context.asValue(optional);
            Value converted = PythonConversion.convertValue(source, Value.class);
            assertNotNull(converted);
            assertSame(optional, converted.asHostObject());
            assertEquals(optional, PythonConversion.convertValue(source, Optional.class));
            assertEquals(optional, PythonConversion.convertValue(source, Object.class));
        }
    }

    record OptionalPresence(boolean present) {
    }

    @Test
    void aHostAccessMappingOfAHostOptionalStillApplies() {
        HostAccess access = HostAccess.newBuilder(HostAccess.ALL)
            .targetTypeMapping(Optional.class, OptionalPresence.class, null, optional -> new OptionalPresence(optional.isPresent()))
            .build();
        try (Context local = Context.newBuilder("python").allowHostAccess(access).build()) {
            for (Optional<?> optional : List.of(Optional.of("present"), Optional.empty())) {
                Value source = local.asValue(optional);
                assertEquals(new OptionalPresence(optional.isPresent()), PythonConversion.convertValue(source, OptionalPresence.class));
            }
        }
    }

    @Test
    void testConvertHttpResponseUnwrapsValueCoercibleProxyBody() {
        TestBody body = new TestBody("DevOps");
        ProxyObject proxyBody = new ProxyObject() {
            @Override
            public Object getMember(String key) {
                if (ValueCoercible.HOST_OBJECT_MEMBER.equals(key)) {
                    return new ValueCoercible.HostObjectReference(body);
                }
                return null;
            }

            @Override
            public Object getMemberKeys() {
                return new String[] {ValueCoercible.HOST_OBJECT_MEMBER};
            }

            @Override
            public boolean hasMember(String key) {
                return ValueCoercible.HOST_OBJECT_MEMBER.equals(key);
            }

            @Override
            public void putMember(String key, Value value) {
                // a read-only host object: writes are ignored
            }
        };

        HttpResponse<TestBody> response = PythonHttpConversion.convertHttpResponse(HttpResponse.created(proxyBody), TestBody.class);

        assertSame(body, response.body());
    }

    @Test
    void testConvertHttpResponseConvertsForeignObjectBody() {
        HostAccess hostAccess = HostAccess.newBuilder(HostAccess.ALL)
            .targetTypeMapping(
                Value.class,
                TestBody.class,
                value -> value != null && value.hasMember("name"),
                value -> new TestBody(value.getMember("name").asString())
            )
            .build();
        try (Context mappingContext = Context.newBuilder(PythonContextRuntime.PYTHON)
            .allowHostAccess(hostAccess)
            .allowHostClassLookup(className -> true)
            .build()) {
            Value responseValue = mappingContext.eval(PythonContextRuntime.PYTHON, """
                import java

                HttpResponse = java.type("io.micronaut.http.HttpResponse")

                class Body:
                    def __init__(self, name):
                        self.name = name

                HttpResponse.created(Body("DevOps"))
                """);
            HttpResponse<?> rawResponse = responseValue.as(HttpResponse.class);

            HttpResponse<TestBody> response = PythonHttpConversion.convertHttpResponse(rawResponse, TestBody.class);

            assertEquals(new TestBody("DevOps"), response.body());
        }
    }

    @Test
    void testConvertHttpResponseCopiesPythonContainerBody() {
        Value responseValue = context.eval("python", """
            import java
            HttpResponse = java.type("io.micronaut.http.HttpResponse")
            HttpResponse.ok({"a": [1, {"b": 2}], "t": ("x", 3), "s": {4}})
            """);
        HttpResponse<?> rawResponse = responseValue.as(HttpResponse.class);

        HttpResponse<Object> response = PythonHttpConversion.convertHttpResponse(rawResponse, Object.class);

        // copies made while the Python call holds the context, not views the serializer reads later
        Object body = response.body();
        assertEquals(LinkedHashMap.class, body.getClass());
        Map<?, ?> map = (Map<?, ?>) body;
        assertEquals(ArrayList.class, map.get("a").getClass());
        List<?> list = (List<?>) map.get("a");
        assertEquals(1, list.get(0));
        assertEquals(LinkedHashMap.class, list.get(1).getClass());
        assertEquals(Map.of("b", 2), list.get(1));
        // GraalPy maps the int of a tuple to a Long and that of a list to an Integer, copied or not
        assertEquals(ArrayList.class, map.get("t").getClass());
        List<?> tuple = (List<?>) map.get("t");
        assertEquals("x", tuple.get(0));
        assertEquals(3, ((Number) tuple.get(1)).intValue());
        assertEquals(java.util.LinkedHashSet.class, map.get("s").getClass());
        assertEquals(Set.of(4), map.get("s"));
    }

    @Test
    void testConvertHttpResponseAdaptsAConvertedStreamedBodyToEachDeclaredPublisherType() {
        AtomicInteger subscriptions = new AtomicInteger();
        Publisher<Object> source = Flux.<Object>just("a", "b")
            .doOnSubscribe(ignored -> subscriptions.incrementAndGet());
        HttpResponse<?> shared = HttpResponse.ok(source);

        HttpResponse<Publisher> asPublisher = PythonHttpConversion.convertHttpResponse(shared, Publisher.class);
        Publisher<?> streamed = asPublisher.body();
        HttpResponse<Mono> asMono = PythonHttpConversion.convertHttpResponse(shared, Mono.class);

        // the second caller declares a Mono: the converted body is adapted to it, its items not converted again
        Mono<?> mono = asMono.body();
        assertNotNull(mono);
        assertEquals("a", mono.block());
        HttpResponse<Publisher> again = PythonHttpConversion.convertHttpResponse(shared, Publisher.class);
        // the narrower Mono is not kept: a later caller gets the converted source back, with every item
        assertSame(streamed, again.body());
        assertEquals(List.of("a", "b"), Flux.from(again.body()).collectList().block());
        assertEquals(2, subscriptions.get());
    }

    @Test
    void testConvertHttpResponseGivesEachStreamedAdaptationItsOwnResponse() {
        Publisher<Object> raw = Flux.<Object>just("a", "b");
        MutableHttpResponse<Publisher<Object>> shared = HttpResponse.ok(raw).header("X-Shared", "1");

        HttpResponse<Mono> asMono = PythonHttpConversion.convertHttpResponse(shared, Mono.class);
        HttpResponse<Publisher> asPublisher = PythonHttpConversion.convertHttpResponse(shared, Publisher.class);

        // a later conversion does not change the body of a response already returned to another caller
        Mono<?> mono = asMono.body();
        assertNotNull(mono);
        assertEquals("a", mono.block());
        assertEquals(List.of("a", "b"), Flux.from(asPublisher.body()).collectList().block());
        assertSame(raw, shared.body());
        assertEquals("1", asMono.getHeaders().get("X-Shared"));
        assertEquals("1", asPublisher.getHeaders().get("X-Shared"));
        assertEquals(shared.code(), asMono.code());
        // the same type again is a fresh response over the same converted body, and an adapted response already carries its type
        HttpResponse<Mono> again = PythonHttpConversion.convertHttpResponse(shared, Mono.class);
        assertFalse((Object) again == asMono, "the server changes the response it serves: each caller gets its own");
        assertSame(asMono.body(), again.body());
        HttpResponse<Publisher> reconverted = PythonHttpConversion.convertHttpResponse(asPublisher, Publisher.class);
        assertFalse((Object) reconverted == asPublisher, "an adapted response handed back is copied again");
        assertSame(asPublisher.body(), reconverted.body());
        assertThrows(IllegalArgumentException.class, () -> PythonHttpConversion.convertHttpResponse(asPublisher, Integer.class));
    }

    /**
     * A response type of its own, which a publisher may declare as its item type.
     */
    interface CustomResponse extends MutableHttpResponse<Object> {
    }

    @Test
    void testConvertPublisherEmitsADeclaredResponseSubtypeWithAScalarBody() {
        MutableHttpResponse<Object> delegate = HttpResponse.ok("scalar");
        CustomResponse custom = (CustomResponse) java.lang.reflect.Proxy.newProxyInstance(
            CustomResponse.class.getClassLoader(), new Class<?>[] {CustomResponse.class},
            (proxy, method, args) -> {
                Object result = method.invoke(delegate, args);
                return result == delegate ? proxy : result;
            });

        Publisher<CustomResponse> responses = PythonHttpConversion.convertPublisher(Mono.just(custom), CustomResponse.class);

        // a scalar body is not written over by the server: the response is emitted as it is, of its own type
        assertSame(custom, Mono.from(responses).block());
        assertSame(custom, Mono.from(responses).block());

        // a streamed body is converted on the response itself, which no copy can stand in for
        MutableHttpResponse<Object> streamedDelegate = HttpResponse.ok(Mono.just("a"));
        CustomResponse streamed = (CustomResponse) java.lang.reflect.Proxy.newProxyInstance(
            CustomResponse.class.getClassLoader(), new Class<?>[] {CustomResponse.class},
            (proxy, method, args) -> {
                Object result = method.invoke(streamedDelegate, args);
                return result == streamedDelegate ? proxy : result;
            });
        CustomResponse emitted = Mono.from(PythonHttpConversion.convertPublisher(Mono.just(streamed), CustomResponse.class)).block();
        assertSame(streamed, emitted);
        assertEquals(List.of("a"), Flux.from((Publisher<?>) emitted.body()).collectList().block());

        // served twice: the server writes the value of the body onto the response it serves, and the deferred body
        // runs again for the next subscription
        AtomicInteger runs = new AtomicInteger();
        MutableHttpResponse<Object> deferredDelegate = HttpResponse.ok(Mono.fromSupplier(() -> "run " + runs.incrementAndGet()));
        CustomResponse deferred = (CustomResponse) java.lang.reflect.Proxy.newProxyInstance(
            CustomResponse.class.getClassLoader(), new Class<?>[] {CustomResponse.class},
            (proxy, method, args) -> {
                Object result = method.invoke(deferredDelegate, args);
                return result == deferredDelegate ? proxy : result;
            });
        Publisher<CustomResponse> served = PythonHttpConversion.convertPublisher(Mono.just(deferred), CustomResponse.class);
        for (int request = 1; request <= 2; request++) {
            CustomResponse response = Mono.from(served).block();
            assertSame(deferred, response, "the declared response type is kept");
            Object value = Mono.from((Publisher<?>) response.body()).block();
            assertEquals("run " + request, value);
            response.body(value);
        }
        assertEquals(2, runs.get());

        // a route returning the same response in a fresh publisher on each request: the value the server wrote on
        // the last request is not the route's, and the deferred body runs again
        for (int request = 3; request <= 4; request++) {
            CustomResponse response = Mono.from(PythonHttpConversion.convertPublisher(Mono.just(deferred), CustomResponse.class)).block();
            assertSame(deferred, response, "the declared response type is kept");
            Object value = Mono.from((Publisher<?>) response.body()).block();
            assertEquals("run " + request, value);
            response.body(value);
        }
        assertEquals(4, runs.get());
    }

    @Test
    void testConvertPublisherServesTheBodyTheRouteClearedOnAResponseOfItsOwnType() {
        AtomicInteger runs = new AtomicInteger();
        CustomResponse response = deferredCustomResponse(runs);
        servedOnce(response);

        // the route clears the body the server wrote and returns the response afresh: it stays empty, and the
        // streamed body does not run again
        response.body(null);
        CustomResponse cleared = Mono.from(PythonHttpConversion.convertPublisher(Mono.just(response), CustomResponse.class)).block();
        assertSame(response, cleared);
        assertTrue(cleared.getBody().isEmpty(), "the cleared body stays cleared");
        assertEquals(1, runs.get());
    }

    @Test
    void testConvertPublisherServesTheBodyTheRouteSetOnAResponseOfItsOwnType() {
        AtomicInteger runs = new AtomicInteger();
        CustomResponse response = deferredCustomResponse(runs);
        Publisher<CustomResponse> served = servedOnce(response);

        // the route replaces the body the server wrote and returns the response afresh: that body is served, not
        // the streamed body
        response.body("updated");
        CustomResponse updated = Mono.from(PythonHttpConversion.convertPublisher(Mono.just(response), CustomResponse.class)).block();
        assertSame(response, updated);
        assertEquals("updated", updated.body());
        assertEquals(1, runs.get(), "the streamed body does not run again");
        // replaying the earlier publisher no longer gives the response that body back either
        assertEquals("updated", Mono.from(served).block().body());
    }

    /**
     * A response of a type of its own whose body is a deferred publisher counting its runs.
     */
    private static CustomResponse deferredCustomResponse(AtomicInteger runs) {
        MutableHttpResponse<Object> delegate = HttpResponse.ok(Mono.fromSupplier(() -> "run " + runs.incrementAndGet()));
        return (CustomResponse) java.lang.reflect.Proxy.newProxyInstance(
            CustomResponse.class.getClassLoader(), new Class<?>[] {CustomResponse.class},
            (proxy, method, args) -> {
                Object result = method.invoke(delegate, args);
                return result == delegate ? proxy : result;
            });
    }

    /**
     * Serves a response once, as the server serves a single publisher: the value its body emits is written onto it.
     */
    private static Publisher<CustomResponse> servedOnce(CustomResponse response) {
        Publisher<CustomResponse> served = PythonHttpConversion.convertPublisher(Mono.just(response), CustomResponse.class);
        CustomResponse emitted = Mono.from(served).block();
        assertSame(response, emitted);
        Object value = Mono.from((Publisher<?>) emitted.body()).block();
        assertEquals("run 1", value);
        emitted.body(value);
        return served;
    }

    @Test
    void testConvertPublisherEmitsAResponseOwningAByteBodyAsItIs() {
        MutableByteBodyHttpResponse<?> bytes = MutableByteBodyHttpResponse.of(HttpResponse.ok(),
            AvailableByteArrayBody.create(ReadBufferFactory.getJdkFactory().copyOf("abc", StandardCharsets.UTF_8)));
        try {
            Publisher<HttpResponse> responses = PythonHttpConversion.convertPublisher(Mono.just(bytes), HttpResponse.class);

            // the bytes belong to the response: a copy would send no body and leave them unclosed
            assertSame(bytes, Mono.from(responses).block());
            assertSame(bytes, Mono.from(responses).block());
        } finally {
            bytes.close();
        }

        // an object body beside the encoded bytes: the bytes are what is sent, the body is not written back
        MutableByteBodyHttpResponse<?> encoded = MutableByteBodyHttpResponse.of(HttpResponse.ok("decoded"),
            AvailableByteArrayBody.create(ReadBufferFactory.getJdkFactory().copyOf("encoded", StandardCharsets.UTF_8)));
        try {
            assertSame(encoded, PythonHttpConversion.convertHttpResponse(encoded, Object.class));
            assertSame(encoded, Mono.from(PythonHttpConversion.convertPublisher(Mono.just(encoded), HttpResponse.class)).block());
            assertSame(encoded, PythonHttpConversion.convertHttpResponse(encoded, String.class));
            // a body of another type than the declared one is refused, not handed out as the declared type
            assertThrows(IllegalArgumentException.class, () -> PythonHttpConversion.convertHttpResponse(encoded, Integer.class));
            assertTrue(encoded.hasByteBody(), "the encoded bytes are still the response's");
        } finally {
            encoded.close();
        }
    }

    @Test
    void testConvertHttpResponseChecksTheBodyOfAReadOnlyResponse() {
        HttpResponseWrapper<String> text = new HttpResponseWrapper<>(HttpResponse.ok("text"));

        // a body of the declared type is served as it is
        assertSame(text, PythonHttpConversion.convertHttpResponse(text, String.class));
        assertSame(text, PythonHttpConversion.convertHttpResponse(text, Object.class));
        // one that does not convert is refused, not handed out as the declared type
        assertThrows(IllegalArgumentException.class, () -> PythonHttpConversion.convertHttpResponse(text, Integer.class));

        // one that converts is carried by a copy keeping the status and headers
        HttpResponseWrapper<Long> number = new HttpResponseWrapper<>(HttpResponse.<Long>status(HttpStatus.ACCEPTED).body(42L).header("X-Test", "kept"));
        HttpResponse<Integer> converted = PythonHttpConversion.convertHttpResponse(number, Integer.class);
        Integer body = converted.body();
        assertEquals(42, body);
        assertEquals(HttpStatus.ACCEPTED, converted.getStatus());
        assertEquals("kept", converted.getHeaders().get("X-Test"));
    }

    @Test
    void testConvertPublisherEmitsAResponseOfItsOwnToEverySubscription() {
        Publisher<HttpResponse> responses = PythonHttpConversion.convertPublisher(
            Flux.just(HttpResponse.ok(Mono.just("a")).header("X-Held", "1")), HttpResponse.class);

        MutableHttpResponse<Object> first = (MutableHttpResponse<Object>) Flux.from(responses).blockFirst();
        assertNotNull(first);
        Object body = first.body();
        // as RouteResult.singleBodyResponse does: the server writes the emitted value onto the response it serves
        first.body(((Mono<?>) body).block());

        HttpResponse<?> second = Flux.from(responses).blockFirst();
        assertNotNull(second);
        assertFalse((Object) second == first, "each subscription is emitted a response of its own");
        assertSame(body, second.body(), "the converted body is carried, not converted again");
        assertEquals("1", second.getHeaders().get("X-Held"));
        assertEquals("a", ((Mono<?>) second.body()).block());
    }

    @Test
    void testConvertHttpResponseServesAnAlreadyConvertedResponseOnEveryRequest() {
        // a route holding a response converted earlier hands it back on every request
        HttpResponse<Mono> converted = PythonHttpConversion.convertHttpResponse(HttpResponse.ok(Mono.just("a")), Mono.class);
        Mono<?> body = converted.body();

        for (int request = 1; request <= 2; request++) {
            HttpResponse<Mono> served = PythonHttpConversion.convertHttpResponse(converted, Mono.class);
            assertFalse((Object) served == converted, "request " + request + " is served a response of its own");
            Mono<?> servedBody = served.body();
            assertNotNull(servedBody);
            // as RouteResult.singleBodyResponse does: the server writes the emitted value onto the response it serves
            ((MutableHttpResponse<Object>) (MutableHttpResponse<?>) served).body(servedBody.block());
            assertEquals("a", served.body());
            assertSame(body, converted.body(), "request " + request + " leaves the held response its publisher");
        }
    }

    @Test
    void testConvertHttpResponseGivesAnObjectCallerEveryItemAfterAMonoCaller() {
        HttpResponse<?> shared = HttpResponse.ok(Flux.<Object>just("a", "b"));

        PythonHttpConversion.convertHttpResponse(shared, Mono.class);
        HttpResponse<Object> asObject = PythonHttpConversion.convertHttpResponse(shared, Object.class);

        assertEquals(List.of("a", "b"), Flux.from((Publisher<?>) asObject.body()).collectList().block());
    }

    @Test
    void testConvertHttpResponseFailsForAScalarTypeAfterAStreamedConversion() {
        HttpResponse<?> shared = HttpResponse.ok(Flux.<Object>just(1, 2));

        PythonHttpConversion.convertHttpResponse(shared, Publisher.class);

        // a streamed body is not an Integer: the mismatch fails as it does for the first caller
        assertThrows(IllegalArgumentException.class, () -> PythonHttpConversion.convertHttpResponse(shared, Integer.class));
        assertThrows(IllegalArgumentException.class,
            () -> PythonHttpConversion.convertHttpResponse(HttpResponse.ok(Flux.<Object>just(1, 2)), Integer.class));
    }

    @Test
    void testConvertPublisherCopiesTheItemsOfAnEagerPublisherWhileTheCallHoldsTheContext() {
        context.eval("python", """
            import java
            Flux = java.type("reactor.core.publisher.Flux")
            Mono = java.type("reactor.core.publisher.Mono")
            Publishers = java.type("io.micronaut.core.async.publisher.Publishers")
            body = {"n": [1]}
            other = {"m": [2]}
            just = Flux.just(body)
            mono = Mono.just(body)
            array = Flux.just(body, other)
            micronaut = Publishers.just(body)
            """);
        Value bindings = context.getBindings("python");
        Publisher<Object> just = PythonHttpConversion.convertPublisher(bindings.getMember("just"), Object.class);
        Publisher<Object> mono = PythonHttpConversion.convertPublisher(bindings.getMember("mono"), Object.class);
        Publisher<Object> array = PythonHttpConversion.convertPublisher(bindings.getMember("array"), Object.class);
        Publisher<Object> micronaut = PythonHttpConversion.convertPublisher(bindings.getMember("micronaut"), Object.class);

        // the items are read after the call: Python changes them, then its context is closed
        context.eval("python", "body['n'].append(9)\nother['m'].append(9)");
        context.close();

        assertCopies(List.of(Map.of("n", List.of(1))), just);
        assertCopies(List.of(Map.of("n", List.of(1))), mono);
        assertCopies(List.of(Map.of("n", List.of(1)), Map.of("m", List.of(2))), array);
        assertCopies(List.of(Map.of("n", List.of(1))), micronaut);
        assertTrue(mono instanceof Mono<?>, "a Mono stays a Mono");
        assertTrue(Publishers.isSingle(micronaut.getClass()), "a single publisher stays single");
    }

    @Test
    void testConvertHttpResponseCopiesTheItemsOfAnEagerStreamedBodyWhileTheCallHoldsTheContext() {
        context.eval("python", """
            import java
            HttpResponse = java.type("io.micronaut.http.HttpResponse")
            Flux = java.type("reactor.core.publisher.Flux")
            Publishers = java.type("io.micronaut.core.async.publisher.Publishers")
            body = {"n": [1]}
            flux = HttpResponse.ok(Flux.just(body))
            micronaut = HttpResponse.ok(Publishers.just(body))
            """);
        Value bindings = context.getBindings("python");
        HttpResponse<Object> flux = PythonHttpConversion.convertHttpResponse(bindings.getMember("flux"), Object.class);
        HttpResponse<Object> micronaut = PythonHttpConversion.convertHttpResponse(bindings.getMember("micronaut"), Object.class);

        context.eval("python", "body['n'].append(9)");
        context.close();

        assertNotNull(flux);
        assertNotNull(micronaut);
        assertCopies(List.of(Map.of("n", List.of(1))), (Publisher<?>) flux.body());
        assertCopies(List.of(Map.of("n", List.of(1))), (Publisher<?>) micronaut.body());
    }

    @Test
    void testConvertPublisherKeepsALazyPublisherLazy() {
        AtomicInteger assembled = new AtomicInteger();
        Publisher<Object> lazy = Flux.defer(() -> {
            assembled.incrementAndGet();
            return Flux.<Object>just("a");
        });

        Publisher<Object> converted = PythonHttpConversion.convertPublisher(lazy, Object.class);

        assertEquals(0, assembled.get(), "converting a lazy publisher does not subscribe to it");
        assertEquals(List.of("a"), Flux.from(converted).collectList().block());
        assertEquals(1, assembled.get());
    }

    @Test
    void testConvertHttpResponseCreatesOneStreamedBodyUnderConcurrentConversions() throws Exception {
        int threads = 16;
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < 50; round++) {
                HttpResponse<?> shared = HttpResponse.ok(Flux.defer(() -> Flux.<Object>just("a", "b")));
                java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(threads);
                List<java.util.concurrent.Future<HttpResponse<?>>> futures = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    Class<?> type = i % 2 == 0 ? Publisher.class : Mono.class;
                    futures.add(executor.submit(() -> {
                        barrier.await();
                        return PythonHttpConversion.convertHttpResponse(shared, type);
                    }));
                }
                Set<Object> asPublisher = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                Set<Object> asMono = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                Set<HttpResponse<?>> responses = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                for (int i = 0; i < threads; i++) {
                    HttpResponse<?> converted = futures.get(i).get(30, java.util.concurrent.TimeUnit.SECONDS);
                    responses.add(converted);
                    (i % 2 == 0 ? asPublisher : asMono).add(converted.body());
                }

                // one conversion of the body, and one adapted body for each declared type, whichever thread came
                // first; each caller has a response of its own
                assertEquals(1, asPublisher.size(), "round " + round);
                assertEquals(1, asMono.size(), "round " + round);
                assertEquals(threads, responses.size(), "round " + round);
                Object publisherBody = asPublisher.iterator().next();
                assertSame(publisherBody, PythonHttpConversion.convertHttpResponse(shared, Publisher.class).body());
                assertSame(publisherBody, PythonHttpConversion.convertHttpResponse(shared, Object.class).body(),
                    "every declared type adapts the same converted source");
                assertEquals(List.of("a", "b"), Flux.from((Publisher<?>) publisherBody).collectList().block());
                assertEquals("a", ((Mono<?>) asMono.iterator().next()).block());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void testConvertHttpResponseCopyKeepsCookiesHeadersAndTheBodyWriter() {
        io.micronaut.http.body.MessageBodyWriter<Object> writer = (type, mediaType, object, headers, out) -> { };
        MutableHttpResponse<Publisher<Object>> shared = HttpResponse.<Publisher<Object>>status(io.micronaut.http.HttpStatus.ACCEPTED, "Taken")
            .body((Publisher<Object>) Flux.<Object>just("a"))
            .cookie(io.micronaut.http.cookie.Cookie.of("session", "s1").httpOnly(true))
            .contentType(io.micronaut.http.MediaType.APPLICATION_JSON_TYPE)
            .characterEncoding(StandardCharsets.UTF_16)
            .locale(java.util.Locale.CANADA_FRENCH)
            .header("X-Shared", "1");
        shared.bodyWriter((io.micronaut.http.body.MessageBodyWriter) writer);

        HttpResponse<Publisher> copy = PythonHttpConversion.convertHttpResponse(shared, Publisher.class);

        assertFalse((Object) copy == shared, "the adapted body is carried by a copy");
        assertEquals(202, copy.code());
        assertEquals("Taken", copy.reason());
        io.micronaut.http.cookie.Cookie cookie = copy.getCookies().get("session");
        assertNotNull(cookie, "the cookie of the response is kept");
        assertEquals("s1", cookie.getValue());
        assertTrue(cookie.isHttpOnly());
        assertEquals(1, copy.getHeaders().getAll(io.micronaut.http.HttpHeaders.SET_COOKIE).size());
        assertEquals(shared.getContentType(), copy.getContentType());
        assertEquals(StandardCharsets.UTF_16, copy.getCharacterEncoding());
        assertEquals(shared.getLocale(), copy.getLocale());
        assertEquals(shared.getHeaders().get(io.micronaut.http.HttpHeaders.CONTENT_LANGUAGE), copy.getHeaders().get(io.micronaut.http.HttpHeaders.CONTENT_LANGUAGE));
        assertEquals("1", copy.getHeaders().get("X-Shared"));
        assertSame(writer, copy.getBodyWriter().orElse(null));
    }

    @Test
    void testConvertHttpResponseGivesEachConversionAResponseTheServerMayChange() {
        HttpResponse<?> shared = HttpResponse.ok(Mono.just("a"));

        MutableHttpResponse<?> first = (MutableHttpResponse<?>) PythonHttpConversion.convertHttpResponse(shared, Mono.class);
        // the server writes the emitted value of a single publisher onto the response it serves
        first.body("a");
        HttpResponse<Mono> second = PythonHttpConversion.convertHttpResponse(shared, Mono.class);

        Object body = second.body();
        assertTrue(body instanceof Mono<?>, "the second request is served the converted publisher, not the value of the first: " + body);
        assertEquals("a", ((Mono<?>) body).block());
    }

    @Test
    void testConvertPublisherEmitsTheConvertedItemsBeforeAFailedConversion() {
        Value publisherValue = context.eval("python", """
            import java
            Flux = java.type("reactor.core.publisher.Flux")
            loop = {"name": "loop"}
            loop["self"] = [loop]
            Flux.just({"n": [1]}, loop)
            """);

        Publisher<Object> converted = PythonHttpConversion.convertPublisher(publisherValue, Object.class);
        context.close();

        List<reactor.core.publisher.Signal<Object>> signals = Flux.from(converted).materialize().collectList().block();
        assertNotNull(signals);
        assertEquals(2, signals.size(), signals.toString());
        assertTrue(signals.get(0).isOnNext());
        assertEquals(Map.of("n", List.of(1)), signals.get(0).get());
        assertTrue(signals.get(1).isOnError());
        assertTrue(signals.get(1).getThrowable() instanceof IllegalArgumentException, signals.toString());
    }

    @Test
    void testConvertPublisherReadsOnlyConstantPublishersEagerly() {
        AtomicInteger runs = new AtomicInteger();
        List<Publisher<Object>> lazy = List.of(
            Mono.error(() -> {
                runs.incrementAndGet();
                return new IllegalStateException("mono");
            }),
            Flux.error(() -> {
                runs.incrementAndGet();
                return new IllegalStateException("flux");
            }),
            Mono.fromCallable(() -> {
                runs.incrementAndGet();
                return "callable";
            }),
            Mono.fromSupplier(() -> {
                runs.incrementAndGet();
                return "supplier";
            }));

        List<Publisher<Object>> converted = new ArrayList<>();
        for (Publisher<Object> publisher : lazy) {
            converted.add(PythonHttpConversion.convertPublisher(publisher, Object.class));
        }
        assertEquals(0, runs.get(), "converting a publisher whose items are computed does not compute them");

        for (Publisher<Object> publisher : converted) {
            Flux.from(publisher).onErrorResume(e -> Flux.empty()).collectList().block();
        }
        assertEquals(lazy.size(), runs.get(), "each runs once, on subscription");
        assertEquals(List.of("a"), Flux.from(PythonHttpConversion.convertPublisher(Mono.justOrEmpty("a"), Object.class)).collectList().block());
        assertEquals(List.of(), Flux.from(PythonHttpConversion.convertPublisher(Flux.empty(), Object.class)).collectList().block());
    }

    @Test
    void testConvertHttpResponseCopyKeepsEverySetCookieHeaderOnce() {
        MutableHttpResponse<Publisher<Object>> shared = HttpResponse.<Publisher<Object>>ok((Publisher<Object>) Flux.<Object>just("a"))
            .cookie(io.micronaut.http.cookie.Cookie.of("session", "s1"))
            .header(io.micronaut.http.HttpHeaders.SET_COOKIE, "raw=r1; Path=/");

        HttpResponse<Publisher> copy = PythonHttpConversion.convertHttpResponse(shared, Publisher.class);

        assertEquals(shared.getHeaders().getAll(io.micronaut.http.HttpHeaders.SET_COOKIE),
            copy.getHeaders().getAll(io.micronaut.http.HttpHeaders.SET_COOKIE));
        assertEquals(2, copy.getHeaders().getAll(io.micronaut.http.HttpHeaders.SET_COOKIE).size());
        assertNotNull(copy.getCookies().get("session"));
    }

    private static void assertCopies(List<?> expected, Publisher<?> publisher) {
        List<?> items = Flux.from(publisher).collectList().block();
        assertEquals(expected, items);
        assertNotNull(items);
        for (Object item : items) {
            assertEquals(LinkedHashMap.class, item.getClass(), "a Java copy, not a view of the Python dict");
        }
    }

    @Test
    void testConvertHttpResponseCopyIsDetachedFromThePythonContainer() {
        context.eval("python", """
            import java
            HttpResponse = java.type("io.micronaut.http.HttpResponse")
            body = {"items": [1]}
            response = HttpResponse.ok(body)
            """);
        HttpResponse<?> rawResponse = context.getBindings("python").getMember("response").as(HttpResponse.class);

        HttpResponse<Object> response = PythonHttpConversion.convertHttpResponse(rawResponse, Object.class);
        context.eval("python", "body['items'].append(2)\nbody['late'] = True");

        assertEquals(Map.of("items", List.of(1)), response.body());
    }

    @Test
    void testConvertHttpResponseRefusesBodyThatContainsItself() {
        Value responseValue = context.eval("python", """
            import java
            HttpResponse = java.type("io.micronaut.http.HttpResponse")
            body = {"name": "loop"}
            body["self"] = [body]
            HttpResponse.ok(body)
            """);
        HttpResponse<?> rawResponse = responseValue.as(HttpResponse.class);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> PythonHttpConversion.convertHttpResponse(rawResponse, Object.class));
        assertTrue(error.getMessage().contains("contains itself"), error.getMessage());
    }

    @Test
    void testConvertHttpResponseKeepsSharedContainersThatAreNotCycles() {
        Value responseValue = context.eval("python", """
            import java
            HttpResponse = java.type("io.micronaut.http.HttpResponse")
            shared = {"n": 1}
            HttpResponse.ok({"first": shared, "second": shared})
            """);
        HttpResponse<?> rawResponse = responseValue.as(HttpResponse.class);

        HttpResponse<Object> response = PythonHttpConversion.convertHttpResponse(rawResponse, Object.class);

        assertEquals(Map.of("first", Map.of("n", 1), "second", Map.of("n", 1)), response.body());
    }

    @Test
    void testConvertHttpResponseCopiesTypedContainerBody() {
        Value responseValue = context.eval("python", """
            import java
            HttpResponse = java.type("io.micronaut.http.HttpResponse")
            HttpResponse.ok({"a": [1, {"b": 2}]})
            """);
        HttpResponse<?> rawResponse = responseValue.as(HttpResponse.class);

        HttpResponse<Map> response = PythonHttpConversion.convertHttpResponse(rawResponse, Map.class);

        assertEquals(LinkedHashMap.class, response.body().getClass());
        assertEquals(ArrayList.class, ((Map<?, ?>) response.body()).get("a").getClass());
    }

    @Test
    void testConvertHttpResponseFailsWhenTheBodyDoesNotConvertToTheDeclaredType() {
        Value responseValue = context.eval("python", """
            import java
            HttpResponse = java.type("io.micronaut.http.HttpResponse")
            HttpResponse.ok({"unknown": 1})
            """);
        HttpResponse<?> rawResponse = responseValue.as(HttpResponse.class);

        // the raw dict must not be served in place of the declared body type
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> PythonHttpConversion.convertHttpResponse(rawResponse, TestBody.class));
        assertTrue(error.getMessage().contains(TestBody.class.getName()), error.getMessage());
    }

    @Test
    void testConvertPublisherCopiesServerSentEventData() {
        Value publisherValue = context.eval("python", """
            import java
            Event = java.type("io.micronaut.http.sse.Event")
            Flux = java.type("reactor.core.publisher.Flux")
            Flux.just(Event.of({"n": [1, 2]}).id("7").name("tick").comment("c").retry(java.type("java.time.Duration").ofSeconds(3)))
            """);

        Object item = reactor.core.publisher.Flux.from(PythonHttpConversion.convertPublisher(publisherValue, io.micronaut.http.sse.Event.class))
            .blockFirst();

        io.micronaut.http.sse.Event<?> event = (io.micronaut.http.sse.Event<?>) item;
        assertNotNull(event);
        assertEquals(LinkedHashMap.class, event.getData().getClass());
        assertEquals(Map.of("n", List.of(1, 2)), event.getData());
        assertEquals("7", event.getId());
        assertEquals("tick", event.getName());
        assertEquals("c", event.getComment());
        assertEquals(Duration.ofSeconds(3), event.getRetry());
    }

    @Test
    void testConvertPublisherCopiesPythonContainerItems() {
        Value publisherValue = context.eval("python", """
            import java
            Flux = java.type("reactor.core.publisher.Flux")
            Flux.just({"n": [1]})
            """);

        Object item = reactor.core.publisher.Flux.from(PythonHttpConversion.convertPublisher(publisherValue, Object.class)).blockFirst();

        assertEquals(LinkedHashMap.class, item.getClass());
        assertEquals(ArrayList.class, ((Map<?, ?>) item).get("n").getClass());
    }

    @Test
    void testConvertSetWithIntegers() {
        // Create a Python set with integers
        Value pythonSet = context.eval("python", "{1, 2, 3, 4, 5}");

        // Test conversion with Integer type
        Set<Integer> result = PythonConversion.convertSet(pythonSet, Integer.class);

        assertNotNull(result);
        assertEquals(5, result.size());
        assertTrue(result.contains(1));
        assertTrue(result.contains(2));
        assertTrue(result.contains(3));
        assertTrue(result.contains(4));
        assertTrue(result.contains(5));
    }

    @Test
    void testConvertSetWithStrings() {
        // Create a Python set with strings
        Value pythonSet = context.eval("python", "{'hello', 'world', 'test'}");

        // Test conversion with String type
        Set<String> result = PythonConversion.convertSet(pythonSet, String.class);

        assertNotNull(result);
        assertEquals(3, result.size());
        assertTrue(result.contains("hello"));
        assertTrue(result.contains("world"));
        assertTrue(result.contains("test"));
    }

    @Test
    void convertListWalksAGeneratorOnce() {
        Value generator = context.eval("python", "(n * n for n in range(4))");

        assertEquals(List.of(0, 1, 4, 9), PythonConversion.convertList(generator, Integer.class));
    }

    @Test
    void convertListReadsSetsAndDictViewsThroughTheIterator() {
        Value pythonSet = context.eval("python", "{3}");
        Value keys = context.eval("python", "{'a': 1, 'b': 2}.keys()");

        assertEquals(List.of(3), PythonConversion.convertList(pythonSet, Integer.class));
        assertEquals(List.of("a", "b"), PythonConversion.convertList(keys, String.class));
    }

    @Test
    void convertListUsesTheSequenceProtocolWithoutIter() {
        Value sequence = context.eval("python", """
            class Digits:
                def __len__(self):
                    return 3
                def __getitem__(self, index):
                    if index >= 3:
                        raise IndexError(index)
                    return str(index)
            Digits()
            """);

        assertEquals(List.of("0", "1", "2"), PythonConversion.convertList(sequence, String.class));
    }

    @Test
    void testConvertSetEmpty() {
        // Create an empty Python set
        Value pythonSet = context.eval("python", "set()");

        // Test conversion with Integer type
        Set<Integer> result = PythonConversion.convertSet(pythonSet, Integer.class);

        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    void testConvertSetNull() {
        // Test conversion with null value
        Set<Integer> result = PythonConversion.convertSet(null, Integer.class);

        assertNull(result);
    }

    @Test
    void testConvertSetPythonNone() {
        // Test conversion with Python None value
        Set<Integer> result = PythonConversion.convertSet(context.eval("python", "lambda: None").execute(), Integer.class);

        assertNull(result);
    }

    @Test
    void testNestedCollections() {
        // Create a Python list containing nested structures
        Value pythonList = context.eval("python", "[{'name': 'John', 'age': 30}, {'name': 'Jane', 'age': 25}]");

        // Test conversion - this should work with Object types
        List<Object> result = PythonConversion.convertList(pythonList, Object.class);

        assertNotNull(result);
        assertEquals(2, result.size());
        // The nested conversion depends on the convertValue implementation
    }

    @Test
    void testPrimitiveTypeConversion() {
        // Test individual primitive conversions by testing with collections
        List<Integer> intList = PythonConversion.convertList(context.eval("python", "[42]"), Integer.class);
        assertEquals(1, intList.size());
        assertEquals(42, intList.get(0));

        List<String> stringList = PythonConversion.convertList(context.eval("python", "['hello']"), String.class);
        assertEquals(1, stringList.size());
        assertEquals("hello", stringList.get(0));
    }

    @Test
    void testArrayConversion() {
        // Test conversion of Python arrays to Java collections
        Value pythonArray = context.eval("python", "[1, 2, 3]");

        List<Integer> result = PythonConversion.convertList(pythonArray, Integer.class);
        assertNotNull(result);
        assertEquals(3, result.size());
        assertEquals(List.of(1, 2, 3), result);
    }

    private record TestBody(String name) implements ValueCoercible {
        @Override
        public Value asPolyglotValue() {
            throw new UnsupportedOperationException("This test should unwrap the host object without converting through Python");
        }
    }

    private enum TestLanguage {
        GROOVY,
        JAVA,
        KOTLIN
    }

    interface HostModelInterface {

        void addAttribute(String name, Object value);
    }

    public interface AsyncSender {
        default String sendAsync(String email) {
            return "default:" + email;
        }
    }

    static final class HostModel extends java.util.HashMap<String, Object> implements HostModelInterface {

        @Override
        public void addAttribute(String name, Object value) {
            put(name, value);
        }
    }

    public static final class ClassAcceptor {
        public static String name(Class<?> type) {
            return type.getName();
        }
    }

    /**
     * A generic API used with its type arguments erased, as {@code RedisCommands<byte[], byte[]>} is on
     * a raw-typed bean: the parameters of {@code set} are {@code Object} at the interop boundary.
     *
     * @param <K> The key type
     * @param <V> The value type
     */
    public static final class ErasedStore<K, V> {
        private Object key;
        private Object value;

        public void set(K key, V value) {
            this.key = key;
            this.value = value;
        }

        public Object key() {
            return key;
        }

        public Object value() {
            return value;
        }
    }

    /**
     * A method parameter that is a type variable: it erases to {@code Object}, which is the signature a
     * call from Python resolves against.
     */
    public static final class ErasedParameter {

        private final List<Object> received = new ArrayList<>();

        public <T> void accept(T value) {
            received.add(value);
        }

        List<Object> received() {
            return received;
        }
    }

    /**
     * The shape of a Micronaut Data repository: the identifier of {@code CrudRepository.findById(ID)}
     * and {@code existsById(ID)} is a type variable, so a Python {@code uuid.UUID} passed to either
     * reaches an {@code Object} parameter.
     */
    public static final class ErasedRepository<ID> {

        private final Map<Object, String> rows = new LinkedHashMap<>();

        void save(ID id, String row) {
            rows.put(id, row);
        }

        public boolean existsById(ID id) {
            return rows.containsKey(id);
        }

        public Optional<String> findById(ID id) {
            return Optional.ofNullable(rows.get(id));
        }
    }

    @Test
    void convertValueFastPathsAndNestedTemporalCoercionPreserveValues() {
        assertEquals("hello", PythonConversion.convertValue(context.eval("python", "'hello'"), String.class));
        assertEquals(42, PythonConversion.convertValue(context.eval("python", "42"), int.class));
        assertEquals(42L, PythonConversion.convertValue(context.eval("python", "42"), Long.class));
        assertEquals(List.of(1, 2), PythonConversion.convertValue(context.eval("python", "[1, 2]"), List.class));

        LocalDate today = LocalDate.of(2026, 12, 7);
        Duration span = Duration.ofSeconds(30);
        Object coerced = PythonCoercion.coerceToContext(List.of(today, span, List.of("a", 1)), context, List.class);
        assertNotNull(coerced);
        // the values are Python objects, so the lists are native Python lists
        assertEquals("[datetime.date(2026, 12, 7), datetime.timedelta(seconds=30), ['a', 1]]", coerced.toString());
        Value pyCheck = context.eval("python", "lambda x: [type(x[0]).__name__, x[0].year, int(x[1].total_seconds()), list(x[2])]");
        assertEquals(List.of("date", 2026, 30, List.of("a", 1)), PythonConversion.convertValue(pyCheck.execute(coerced), List.class));
    }
}
