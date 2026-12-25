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

import io.micronaut.context.ApplicationContext;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An object of a class the configuration is bound to has one copy on every event loop for as long as it is a bean.
 * The loops drop their copies when Micronaut destroys the bean, as it does with one that is refreshed.
 */
class JsSharedDataTest {

    @Test
    void theLoopsDropTheirCopiesOfASharedObjectThatIsDestroyed() throws Exception {
        try (ApplicationContext context = ApplicationContext.builder()
            // an application that has a bean written in TypeScript runs JavaScript
            .singletons((JsBeanHolder) () -> new JsBean("/app/none.js", "None"))
            .start()) {
            JsEventLoopGroup group = context.getBean(JsRuntime.class).group();
            int loops = group.size();
            Settings settings = new Settings();
            context.registerSingleton(Settings.class, settings);
            Map<JsEventLoop, Value> copies = new ConcurrentHashMap<>();
            for (JsEventLoop loop : group.loops()) {
                assertTrue(loop.submit(() -> {
                    Value copy = loop.dataObject(settings);
                    copies.put(loop, copy);
                    return copy.equals(loop.dataObject(settings));
                }).get(20, TimeUnit.SECONDS), "A loop has one copy of a shared object");
            }
            assertEquals(loops, settings.copied.get());
            // each loop brings its copy up to date
            group.dataInjected(settings);
            assertEquals(2 * loops, settings.copied.get());

            context.destroyBean(Settings.class);

            // no loop has a copy to bring up to date
            group.dataInjected(settings);
            assertEquals(2 * loops, settings.copied.get());
            for (JsEventLoop loop : group.loops()) {
                assertFalse(loop.submit(() -> copies.get(loop).equals(loop.dataObject(settings))).get(20, TimeUnit.SECONDS),
                    "A loop kept its copy of a shared object that was destroyed");
            }
        }
    }

    // Micronaut assigns the properties of the Java object and then tells the loops. A method that a loop runs meanwhile
    // runs on the values before, and has assigned nothing of them
    @Test
    void aMethodThatRunsAsTheObjectIsBoundAgainDoesNotBringTheOldValuesBack(@TempDir Path classes) throws Exception {
        withShop(classes, (group, shop) -> {
            CountDownLatch runs = new CountDownLatch(1);
            CountDownLatch bound = new CountDownLatch(1);
            CompletableFuture<String> described = group.loops().get(0).submit(() -> shop.call("describe", (Runnable) () -> {
                runs.countDown();
                await(bound);
            }));
            await(runs);
            shop.name = "Market";
            shop.tags = List.of("new");
            shop.numbers = Map.of("a", 2);
            bound.countDown();
            assertEquals("Corner of old", described.get(20, TimeUnit.SECONDS));
            group.dataInjected(shop);

            assertEquals("Market", shop.name);
            assertEquals(List.of("new"), shop.tags);
            assertEquals(Map.of("a", 2), shop.numbers);
            assertEveryCopy(group, shop, "Market of new with 2");
        });
    }

    @Test
    void whatAMethodAssignsReachesTheObjectAndEveryCopyBesideWhatIsBoundMeanwhile(@TempDir Path classes) throws Exception {
        withShop(classes, (group, shop) -> {
            CountDownLatch runs = new CountDownLatch(1);
            CountDownLatch bound = new CountDownLatch(1);
            CompletableFuture<String> tagged = group.loops().get(0).submit(() -> shop.call("tag", (Runnable) () -> {
                runs.countDown();
                await(bound);
            }));
            await(runs);
            shop.name = "Market";
            bound.countDown();
            tagged.get(20, TimeUnit.SECONDS);

            // the method added to the list the object holds, and to the map in it
            assertEquals("Market", shop.name);
            assertEquals(List.of("old", "tagged"), shop.tags);
            assertEquals(Map.of("a", 1, "b", 5), shop.numbers);
            for (JsEventLoop loop : group.loops()) {
                loop.submit(() -> true).get(20, TimeUnit.SECONDS);
            }
            assertEveryCopy(group, shop, "Market of old,tagged with 1");
        });
    }

    private static void assertEveryCopy(JsEventLoopGroup group, Shop shop, String description) throws Exception {
        for (JsEventLoop loop : group.loops()) {
            assertEquals(description, loop.submit(() -> loop.dataObject(shop).invokeMember("description").asString()).get(20, TimeUnit.SECONDS));
        }
    }

    private static void withShop(Path classes, ShopTest test) throws Exception {
        Path module = classes.resolve("META-INF/micronaut/typescript/modules/app/shop.js");
        Files.createDirectories(module.getParent());
        Files.writeString(module, """
            export class Shop {
                description() { return `${this.name} of ${this.tags} with ${this.numbers.a}`; }
                describe(meanwhile) { const said = `${this.name} of ${this.tags}`; meanwhile.run(); return said; }
                tag(meanwhile) { this.tags.push("tagged"); this.numbers.b = 5; meanwhile.run(); return ""; }
            }
            """);
        try (URLClassLoader classLoader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, JsSharedDataTest.class.getClassLoader());
             ApplicationContext context = ApplicationContext.builder(classLoader).singletons((JsBeanHolder) () -> new JsBean("/app/none.js", "None")).start()) {
            JsEventLoopGroup group = context.getBean(JsRuntime.class).group();
            Shop shop = new Shop();
            for (JsEventLoop loop : group.loops()) {
                loop.submit(() -> loop.dataObject(shop)).get(20, TimeUnit.SECONDS);
            }
            test.run(group, shop);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(20, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private interface ShopTest {
        void run(JsEventLoopGroup group, Shop shop) throws Exception;
    }

    /**
     * What the build writes for a class the configuration is bound to that has methods.
     */
    public static final class Shop implements JsSharedData {
        volatile String name = "Corner";
        volatile List<String> tags = List.of("old");
        volatile Map<String, Integer> numbers = Map.of("a", 1);

        String call(String method, Runnable meanwhile) {
            return JsRuntime.data(this, "/app/shop.js", "Shop").call(method, String.class, new Object[]{meanwhile});
        }

        @Override
        public Value asPolyglotValue(JsEventLoop loop) {
            Value copy = loop.exported("/app/shop.js", "Shop").newInstance();
            copy.putMember("name", name);
            copy.putMember("tags", JsConversions.copyToJs(loop, tags));
            copy.putMember("numbers", JsConversions.copyToJs(loop, numbers));
            return copy;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void readPolyglotValue(Value object, JsAssignedProperties assigned) {
            if (assigned.contains("name")) {
                name = object.getMember("name").asString();
            }
            if (assigned.contains("tags")) {
                tags = List.copyOf(object.getMember("tags").as(List.class));
            }
            if (assigned.contains("numbers")) {
                numbers = Map.copyOf(object.getMember("numbers").as(Map.class));
            }
        }
    }

    /**
     * What the build writes for a class the configuration is bound to.
     */
    public static final class Settings implements JsSharedData {
        final AtomicInteger copied = new AtomicInteger();

        @Override
        public Value asPolyglotValue(JsEventLoop loop) {
            copied.incrementAndGet();
            return loop.context().eval("js", "({ name: 'settings' })");
        }
    }
}
