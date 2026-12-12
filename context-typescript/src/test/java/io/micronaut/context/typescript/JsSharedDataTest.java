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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
