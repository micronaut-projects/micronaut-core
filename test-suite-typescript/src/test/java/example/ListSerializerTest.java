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
package example;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.ApplicationContextBuilder;
import io.micronaut.context.RuntimeBeanDefinition;
import io.micronaut.context.typescript.JsRuntime;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.serde.Encoder;
import io.micronaut.serde.SerdeRegistry;
import io.micronaut.serde.Serializer;
import io.micronaut.serde.exceptions.SerdeException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedCollection;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The serializer the build writes of a list of a data class makes the calls of the {@code Encoder} that Micronaut
 * Serialization makes, and leaves the list to Micronaut Serialization wherever that would do anything else.
 *
 * <p>An application without these serializers says what Micronaut Serialization does by itself.</p>
 */
class ListSerializerTest {

    private static final String WRITTEN = "ListedSerdeListSerializer";
    private static final String OTHERS = "CustomizedIterableSerializer";

    // the classes are compiled from TypeScript, so they are named and not referenced
    private final Class<?> item = type("example.Listed");

    @ParameterizedTest
    @CsvSource({
        "ALWAYS," + WRITTEN,
        "NON_NULL," + WRITTEN,
        "NON_ABSENT," + WRITTEN,
        "NON_EMPTY," + WRITTEN,
        "NON_DEFAULT," + OTHERS,
        "NEVER," + OTHERS
    })
    void aListIsWrittenAsMicronautSerializationWritesIt(String inclusion, String serializer) throws Exception {
        compare(Map.of("micronaut.serde.serialization.inclusion", inclusion), (context, without) -> {
            assertEquals(serializer, serializerOf(context, listOf(item)));
            assertEquals(OTHERS, serializerOf(without, listOf(item)));
            assertSame(context, without);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "micronaut.serde.property-naming-strategy=SNAKE_CASE",
        "micronaut.serde.serialization.sort-properties-alphabetically=true",
        "micronaut.serde.serialization.write-single-elem-arrays-unwrapped=true",
        "micronaut.serde.serialization.disable-generated-serializer=true",
        "micronaut.serde.serialization.write-date-timestamps-as-nanoseconds=false"
    })
    void aSettingOfTheSerializersIsLeftToMicronautSerialization(String setting) throws Exception {
        int equals = setting.indexOf('=');
        compare(Map.of(setting.substring(0, equals), setting.substring(equals + 1)), (context, without) -> {
            assertEquals(serializerOf(without, listOf(item)), serializerOf(context, listOf(item)));
            assertSame(context, without);
        });
    }

    @Test
    void anObjectOfAClassThatExtendsTheElementIsWrittenAsMicronautSerializationWritesIt() throws Exception {
        compare(Map.of(), (context, without) -> {
            Class<?> extended = type("example.Relisted");
            List<?> list = list(context).stream().filter(extended::isInstance).toList();
            assertEquals(1, list.size());
            assertEquals(WRITTEN, serializerOf(context, listOf(item)));
            assertEquals(json(without, listOf(item), list), json(context, listOf(item), list));
            // there is no serializer of a list of a class that extends another
            assertEquals(serializerOf(without, listOf(extended)), serializerOf(context, listOf(extended)));
            assertEquals(json(without, listOf(extended), list), json(context, listOf(extended), list));
        });
    }

    @Test
    void anyOtherCollectionHasTheSerializerItWouldHaveHad() throws Exception {
        compare(Map.of(), (context, without) -> {
            List<?> list = list(context);
            for (Class<?> collection : List.of(Iterable.class, Collection.class, SequencedCollection.class, List.class, ArrayList.class, Set.class, LinkedHashSet.class)) {
                Object value = Set.class.isAssignableFrom(collection) ? new LinkedHashSet<>(list) : new ArrayList<>(list);
                assertEquals(WRITTEN, serializerOf(context, argument(collection, item)), collection.getName());
                assertEquals(json(without, argument(collection, item), value), json(context, argument(collection, item), value), collection.getName());
                for (Class<?> element : List.of(Object.class, String.class, Integer.class, type("example.ListedPage"), type("example.Relisted"))) {
                    assertEquals(serializerOf(without, argument(collection, element)), serializerOf(context, argument(collection, element)), collection + " of " + element);
                }
                assertEquals(serializerOf(without, Argument.of(collection)), serializerOf(context, Argument.of(collection)), collection.getName());
            }
            // a class that says itself what it is a collection of
            assertEquals(serializerOf(without, Argument.of(Names.class)), serializerOf(context, Argument.of(Names.class)));
            Names names = new Names();
            names.add("a");
            assertEquals("[\"a\"]", json(context, Argument.of(Names.class), names));
            assertEquals(json(without, listOf(Object.class), list), json(context, listOf(Object.class), list));
        });
    }

    @Test
    void aSerializerTheApplicationDeclaresForAListIsTheOneOfTheList() throws Exception {
        for (Argument<?> declared : List.of(listOf(item), listOf(Object.class), Argument.of(List.class, Argument.ofTypeVariable(Object.class, "T")),
            argument(Collection.class, item), argument(Collection.class, Object.class), argument(Iterable.class, item))) {
            compare(Map.of(), declared, (context, without) -> {
                assertEquals("\"declared\"", json(context, listOf(item), list(context)), declared.getTypeString(true));
                assertEquals("{\"items\":\"declared\",\"count\":6}", json(context, Argument.of(type("example.ListedPage")), page(context)), declared.getTypeString(true));
                assertSame(context, without);
            });
        }
    }

    @Test
    void aSerializerTheApplicationDeclaresForWhatAListHoldsIsUsed() throws Exception {
        for (Argument<?> declared : List.of(Argument.of(item), Argument.of(type("example.Rating")), listOf(String.class), argument(Iterable.class, String.class),
            Argument.of(String.class), Argument.of(Integer.class), Argument.of(Double.class), Argument.of(Boolean.class), Argument.of(Long.class))) {
            compare(Map.of(), declared, (context, without) -> {
                assertSame(context, without);
                if (declared.getTypeName().startsWith("example.") || declared.getTypeParameters().length > 0) {
                    assertTrue(json(context, listOf(item), list(context)).contains("\"declared\""), declared.getTypeString(true));
                }
            });
        }
    }

    @Test
    void aFailureSaysWhereItWasAsMicronautSerializationSaysIt() throws Exception {
        compare(Map.of("micronaut.serde.serialization.inclusion", "ALWAYS"), (context, without) -> {
            List<?> list = list(context);
            int count = calls(context, listOf(item), list, -1, null).size();
            assertTrue(count > 100, () -> count + " calls");
            for (Function<String, Exception> failure : List.<Function<String, Exception>>of(SerdeException::new, IOException::new, IllegalStateException::new)) {
                for (int at = 0; at < count; at++) {
                    int failing = at;
                    Exception expected = assertThrows(Exception.class, () -> calls(without, listOf(item), list, failing, failure.apply("no")));
                    Exception thrown = assertThrows(Exception.class, () -> calls(context, listOf(item), list, failing, failure.apply("no")));
                    assertEquals(described(expected), described(thrown), () -> "call " + failing);
                }
            }
        });
    }

    @Test
    void theEncoderIsClosedOnceWhateverAFailureDoes() throws Exception {
        compare(Map.of("micronaut.serde.serialization.inclusion", "ALWAYS"), (context, without) -> {
            List<?> list = list(context);
            int count = calls(context, listOf(item), list, -1, null).size();
            for (int at = 0; at < count; at++) {
                int failing = at;
                List<String> expected = new ArrayList<>();
                List<String> calls = new ArrayList<>();
                // the message of the failure is part of what the error says
                assertThrows(Exception.class, () -> calls(without, listOf(item), list, failing, new Unspeakable(), expected));
                assertThrows(Exception.class, () -> calls(context, listOf(item), list, failing, new Unspeakable(), calls));
                assertEquals(expected, calls, () -> "call " + failing);
                // the first call makes the encoder, and the last closes it: there is nothing to close after either
                assertEquals(failing == 0 || failing == count - 1 ? List.of() : List.of("finishStructure"), calls.subList(failing + 1, calls.size()), () -> "call " + failing);
            }
        });
    }

    // that both make the same calls of the encoder, and write the same JSON, of a list and of an object that has one
    private void assertSame(ApplicationContext context, ApplicationContext without) throws Exception {
        List<?> list = list(context);
        assertEquals(calls(without, listOf(item), list, -1, null), calls(context, listOf(item), list, -1, null));
        assertEquals(calls(without, listOf(item), List.of(), -1, null), calls(context, listOf(item), List.of(), -1, null));
        assertEquals(json(without, listOf(item), list), json(context, listOf(item), list));
        Argument<?> page = Argument.of(type("example.ListedPage"));
        assertEquals(json(without, page, page(context)), json(context, page, page(context)));
    }

    private static void compare(Map<String, Object> properties, Comparison comparison) throws Exception {
        compare(properties, null, comparison);
    }

    // starts the application with the serializers of lists and without, both with a serializer the application declares
    private static void compare(Map<String, Object> properties, @Nullable Argument<?> declared, Comparison comparison) throws Exception {
        try (ApplicationContext context = application(properties, declared).start();
             ApplicationContext without = application(properties, declared)
                 .beansPredicate(bean -> !bean.getBeanType().getName().endsWith("SerdeListSerializer")).start()) {
            comparison.compare(context, without);
        }
    }

    private static ApplicationContextBuilder application(Map<String, Object> properties, @Nullable Argument<?> declared) {
        ApplicationContextBuilder builder = ApplicationContext.builder().properties(properties);
        if (declared != null) {
            Serializer<Object> serializer = (encoder, context, type, value) -> encoder.encodeString("declared");
            builder.beanDefinitions(RuntimeBeanDefinition.builder(Serializer.class, () -> serializer).typeArguments(declared).build());
        }
        return builder;
    }

    private static Class<?> type(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Argument<?> listOf(Class<?> element) {
        return argument(List.class, element);
    }

    private static Argument<?> argument(Class<?> type, Class<?> element) {
        return Argument.of(type, Argument.of(element, "E"));
    }

    // what TypeScript returns
    private static List<?> list(ApplicationContext context) throws Exception {
        return (List<?>) call(context, "all");
    }

    private static Object page(ApplicationContext context) throws Exception {
        return call(context, "page");
    }

    private static Object call(ApplicationContext context, String method) throws Exception {
        Object items = context.getBean(type("example.ListedItems"));
        return context.getBean(JsRuntime.class).group().loops().getFirst().submit(() -> {
            try {
                return items.getClass().getMethod(method).invoke(items);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }).get(10, TimeUnit.SECONDS);
    }

    // the name of the class that serializes a type
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static String serializerOf(ApplicationContext context, Argument type) throws SerdeException {
        Serializer.EncoderContext encoders = context.getBean(SerdeRegistry.class).newEncoderContext(null);
        return encoders.findSerializer(type).createSpecific(encoders, type).getClass().getSimpleName();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static String json(ApplicationContext context, Argument type, Object value) throws IOException {
        return new String(context.getBean(JsonMapper.class).writeValueAsBytes(type, value), StandardCharsets.UTF_8);
    }

    private static String described(Exception failure) {
        return failure + (failure instanceof SerdeException described ? " " + described.getPathAsString() : "") + " " + failure.getCause();
    }

    // The calls of the encoder that serialize a value, of which one can be made to fail
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static List<String> calls(ApplicationContext context, Argument type, Object value, int failing, Exception failure) throws IOException {
        return calls(context, type, value, failing, failure, new ArrayList<>());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static List<String> calls(ApplicationContext context, Argument type, Object value, int failing, Exception failure, List<String> calls) throws IOException {
        Serializer.EncoderContext encoders = context.getBean(SerdeRegistry.class).newEncoderContext(null);
        ((Serializer) encoders.findSerializer(type).createSpecific(encoders, type)).serialize(encoder(calls, failing, failure), encoders, type, value);
        return calls;
    }

    private static Encoder encoder(List<String> calls, int failing, Exception failure) {
        return (Encoder) Proxy.newProxyInstance(ListSerializerTest.class.getClassLoader(), new Class<?>[] {Encoder.class}, (proxy, method, arguments) -> {
            if (method.getName().equals("close")) {
                // what an encoder does by itself
                ((Encoder) proxy).finishStructure();
                return null;
            }
            // the call that fails counts too, so that closing the encoder after it does not fail as well
            calls.add(method.getName() + (arguments == null ? "" : Arrays.toString(arguments)));
            if (calls.size() == failing + 1) {
                throw failure;
            }
            return method.getReturnType() == Encoder.class ? encoder(calls, failing, failure) : null;
        });
    }

    private interface Comparison {
        void compare(ApplicationContext context, ApplicationContext without) throws Exception;
    }

    // a failure that fails when it is asked what it says
    private static final class Unspeakable extends IllegalStateException {
        @Override
        public String getMessage() {
            throw new IllegalArgumentException("no message");
        }
    }

    private static final class Names extends ArrayList<String> {
    }
}
