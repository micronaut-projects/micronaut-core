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
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The TypeScript of the tests names types of the application in its signatures. Those types were compiled with the
 * application, so the tests see them as the Java classes of the class path. The classes are compiled from TypeScript
 * after this one, so they are named and not referenced.
 */
@MicronautTest
class OtherSourceSetTest {

    @Inject
    ApplicationContext context;

    @Test
    void aDataClassOfTheApplicationIsTakenAndReturned() throws Exception {
        Object dune = item("Dune", 12);
        Object emma = item("Emma", 7);

        assertEquals("Emma", get(call("cheapest", List.of(dune, emma)), "name"));
        assertEquals("Dune at 12", call("labelOf", dune));
        Object renamed = call("rename", dune, "Arrakis");
        assertSame(type("Item"), renamed.getClass());
        assertEquals("Arrakis at 12", renamed.getClass().getMethod("label").invoke(renamed));
        assertNull(call("find", "nothing"));
        assertEquals("some", get(call("find", "some"), "name"));
    }

    @Test
    void aDataClassOfTheApplicationIsReturnedLater() throws Exception {
        Object later = ((CompletionStage<?>) call("later", item("Dune", 12))).toCompletableFuture().get(10, TimeUnit.SECONDS);

        assertSame(type("Item"), later.getClass());
        assertEquals("Dune later", get(later, "name"));
    }

    @Test
    void aShapeOfTheApplicationIsTakenAndReturned() throws Exception {
        Object basket = call("basket", "Sam", List.of(item("Dune", 12), item("Emma", 7)));

        assertSame(type("Basket"), basket.getClass());
        assertEquals("Sam", get(basket, "owner"));
        assertEquals(19, call("total", basket));
    }

    @Test
    void aShapeOfTheTestsExtendsOneOfTheApplication() throws Exception {
        Object basket = call("basket", "Sam", List.of(item("Dune", 12)));
        Object gift = call("gift", basket, "for you");

        assertSame(type("Gift"), gift.getClass());
        assertEquals("Sam", get(gift, "owner"));
        assertEquals("for you", get(gift, "note"));
        assertEquals("Dune", get(((List<?>) get(gift, "items")).get(0), "name"));
    }

    @Test
    void aMapOfDataOfTheApplicationIsReturned() throws Exception {
        Map<?, ?> byName = (Map<?, ?>) call("byName", List.of(item("Dune", 12), item("Emma", 7)));

        assertEquals(List.of("Dune", "Emma"), List.copyOf(byName.keySet()));
        assertEquals(7, get(byName.get("Emma"), "price"));
    }

    @Test
    void anEnumOfTheApplicationIsTakenAndReturned() throws Exception {
        Object large = call("sizeOf", item("Dune", 12));

        assertSame(type("Size"), large.getClass());
        assertEquals("LARGE", large.toString());
    }

    @Test
    void aGenericDataClassOfTheApplicationIsTakenAndReturned() throws Exception {
        Object box = call("box", item("Dune", 12));

        assertSame(type("Box"), box.getClass());
        assertEquals("Dune", get(get(box, "content"), "name"));
        assertEquals("Dune", get(call("unbox", box), "name"));
    }

    @Test
    void aDataClassOfTheTestsExtendsOneOfTheApplication() throws Exception {
        Object offer = call("offer", item("Dune", 12), 2);

        assertSame(type("Offer"), offer.getClass());
        assertEquals("Dune", get(offer, "name"));
        assertEquals(12, get(offer, "price"));
        assertEquals(2, get(offer, "discount"));
        assertEquals(10, offer.getClass().getMethod("reduced").invoke(offer));
        assertEquals("Dune at 12", offer.getClass().getMethod("label").invoke(offer));
        assertEquals("Dune at 12", call("labelOf", offer));

        // The application was compiled before the tests declared a class that extends its class. Where a method
        // declares the class of the application, Java is still given the class the object is of.
        Object upgraded = call("upgrade", item("Dune", 12));
        assertSame(type("Offer"), upgraded.getClass());
        assertEquals(1, get(upgraded, "discount"));
        assertSame(type("Offer"), ((List<?>) call("upgraded", List.of(item("Dune", 12), item("Emma", 7)))).get(1).getClass());

        Object created = type("Offer").getConstructor(String.class, int.class, int.class).newInstance("Emma", 7, 1);
        assertEquals("Emma at 7", call("labelOf", created));
        assertEquals(6, created.getClass().getMethod("reduced").invoke(created));
    }

    @Test
    void aDataClassOfTheTestsHoldsDataOfTheApplication() throws Exception {
        Object order = call("order", item("Dune", 12));

        assertEquals("Dune", get(get(order, "item"), "name"));
        assertEquals("SMALL", get(order, "size").toString());
        assertEquals("Dune at 12 SMALL +2", order.getClass().getMethod("describe").invoke(order));
    }

    @Test
    void anErrorOfTheTestsExtendsOneOfTheApplication() throws Exception {
        Throwable outOfStock = assertThrows(Throwable.class, () -> call("refuse", "Dune", false));
        assertSame(type("OutOfStock"), outOfStock.getClass());
        assertEquals("Dune is out of stock", outOfStock.getMessage());

        Throwable discontinued = assertThrows(Throwable.class, () -> call("refuse", "Dune", true));
        assertSame(type("Discontinued"), discontinued.getClass());
        assertEquals("Dune", get(discontinued, "item"));
        assertEquals(2020, get(discontinued, "since"));
    }

    @Test
    void aBeanOfTheTestsImplementsAnInterfaceOfTheApplication() throws Exception {
        assertEquals(2, context.getBeansOfType(type("Pricing")).size());
        Object pricing = context.getBean(type("FullPrice"));

        assertEquals(12, method(type("Pricing"), "price").invoke(pricing, item("Dune", 12)));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void aBeanOfTheTestsCarriesAnAnnotationOfTheApplication() throws Exception {
        Object pricing = context.getBean((Class) type("Pricing"), Qualifiers.byStereotype((Class) type("Featured")));

        assertSame(type("HalfPrice"), pricing.getClass());
        assertEquals(6, method(type("Pricing"), "price").invoke(pricing, item("Dune", 12)));
    }

    @Test
    void aBeanOfTheTestsExtendsAClassOfTheApplication() throws Exception {
        Object pairs = context.getBean(type("Pairs"));

        assertSame(type("Counting"), pairs.getClass().getSuperclass());
        assertEquals(2, method(type("Counting"), "next").invoke(pairs));

        // an object that is no bean, which a method declares as the class of the application
        Object counter = call("counter");
        assertSame(type("Pairs"), counter.getClass());
        assertEquals(2, method(type("Counting"), "next").invoke(counter));
        assertEquals(4, method(type("Counting"), "next").invoke(counter));
    }

    private Object item(String name, int price) throws Exception {
        return type("Item").getConstructor(String.class, int.class).newInstance(name, price);
    }

    private Object call(String name, Object... arguments) throws Exception {
        Class<?> type = type("Orders");
        try {
            return method(type, name).invoke(context.getBean(type), arguments);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        }
    }

    private static Object get(Object object, String property) throws Exception {
        String getter = "get" + Character.toUpperCase(property.charAt(0)) + property.substring(1);
        return object.getClass().getMethod(getter).invoke(object);
    }

    private static Method method(Class<?> type, String name) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name)) {
                return method;
            }
        }
        throw new IllegalArgumentException(type + " has no method " + name);
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName("example." + name);
    }
}
