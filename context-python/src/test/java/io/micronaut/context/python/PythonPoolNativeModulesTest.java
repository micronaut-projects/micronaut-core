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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Without native module isolation GraalPy lets only one context of a process load C extensions, so a
 * pooled application with native access is warned at startup instead of failing some requests.
 * <p>
 * Isolated: the tests switch {@link NativeAccessGraalPyContextCustomizer} and the
 * {@code polyglot.python.IsolateNativeModules} system property on for the whole JVM, which would leak into
 * any test running at the same time if parallel execution were enabled.
 */
@Isolated
final class PythonPoolNativeModulesTest {

    private static final String NATIVE_ACCESS = GraalPyContextConfiguration.PREFIX + ".allow-native-access";
    private static final String ALL_ACCESS = GraalPyContextConfiguration.PREFIX + ".allow-all-access";
    private static final String CONTEXT_ISOLATE = GraalPyContextConfiguration.PREFIX + ".options." + PythonPool.ISOLATE_NATIVE_MODULES_OPTION;
    private static final String ENGINE_OPTIONS = GraalPyEngineFactory.GraalPyEngineConfiguration.PREFIX + ".options";
    private static final String SYSTEM_ISOLATE = "polyglot." + PythonPool.ISOLATE_NATIVE_MODULES_OPTION;
    private static final String ENGINE_EXPERIMENTAL = GraalPyEngineFactory.GraalPyEngineConfiguration.PREFIX + ".allow-experimental-options";
    private static final String POOL_SIZE = PythonPoolConfiguration.PREFIX + ".size";
    private static final String POOL_ENABLED = PythonPoolConfiguration.PREFIX + ".enabled";

    @Test
    void warnsOnlyWhenPooledContextsMayLoadCExtensionsWithoutIsolation() {
        assertNull(PythonPool.nativeModulesWarning(false, false, "Linux"));
        assertNull(PythonPool.nativeModulesWarning(true, true, "Linux"));

        String linux = PythonPool.nativeModulesWarning(true, false, "Linux");
        assertNotNull(linux);
        assertTrue(linux.contains("only one context"), linux);
        assertTrue(linux.contains("graalpy.context.options.\"python.IsolateNativeModules\" = \"true\""), linux);
        assertTrue(linux.contains("patchelf"), linux);
        assertTrue(linux.contains("delvewheel 1.13.0 or later"), linux);
        assertTrue(linux.contains("micronaut.python.pool.enabled = false"), linux);

        // GraalPy cannot relocate Mach-O libraries: the option would break the first context too
        String mac = PythonPool.nativeModulesWarning(true, false, "Mac OS X");
        assertNotNull(mac);
        assertTrue(mac.contains("cannot isolate native modules on macOS"), mac);
        assertTrue(mac.contains("micronaut.python.pool.enabled = false"), mac);
        assertFalse(mac.contains("graalpy.context.options"), mac);
    }

    @Test
    void poolWithNativeAccessWarnsAtStartup() {
        assertWarns(Map.of(NATIVE_ACCESS, true, POOL_SIZE, 2));
        assertWarns(Map.of(ALL_ACCESS, true, POOL_SIZE, 2));
    }

    @Test
    void poolWithNativeAccessFromACustomizerWarnsAtStartup() {
        NativeAccessGraalPyContextCustomizer.enabled = true;
        try {
            // no Micronaut access property is set: the customizer alone allows native access
            assertWarns(Map.of(POOL_SIZE, 2));
        } finally {
            NativeAccessGraalPyContextCustomizer.enabled = false;
        }
    }

    @Test
    void noWarningWhenIsolationIsConfiguredOutsideTheBuilder() {
        // set to false, it is a deliberate choice
        assertNoWarning(Map.of(NATIVE_ACCESS, true, POOL_SIZE, 2, CONTEXT_ISOLATE, "false"));
        // the engine applies an experimental language option, from its options or a system property, only
        // when it allows experimental options itself
        assertNoWarning(Map.of(NATIVE_ACCESS, true, POOL_SIZE, 2, ENGINE_EXPERIMENTAL, true,
            ENGINE_OPTIONS, Map.of(PythonPool.ISOLATE_NATIVE_MODULES_OPTION, "false")));
        String previous = System.setProperty(SYSTEM_ISOLATE, "false");
        try {
            assertNoWarning(Map.of(NATIVE_ACCESS, true, POOL_SIZE, 2, ENGINE_EXPERIMENTAL, true));
        } finally {
            restoreSystemIsolate(previous);
        }
    }

    @Test
    void systemPropertyDoesNotSuppressTheWarningWhenTheEngineIgnoresSystemProperties() {
        String previous = System.setProperty(SYSTEM_ISOLATE, "true");
        try {
            assertWarns(Map.of(NATIVE_ACCESS, true, POOL_SIZE, 2, "graalpy.engine.use-system-properties", false));
        } finally {
            restoreSystemIsolate(previous);
        }
    }

    private static void restoreSystemIsolate(String previous) {
        if (previous == null) {
            System.clearProperty(SYSTEM_ISOLATE);
        } else {
            System.setProperty(SYSTEM_ISOLATE, previous);
        }
    }

    @Test
    void noWarningWithoutNativeAccessOrWithoutPool() {
        assertNoWarning(Map.of(POOL_SIZE, 2));
        assertNoWarning(Map.of(NATIVE_ACCESS, true, POOL_ENABLED, false));
        // an explicit false wins over allow-all-access
        assertNoWarning(Map.of(ALL_ACCESS, true, NATIVE_ACCESS, false, POOL_SIZE, 2));
    }

    private static void assertWarns(Map<String, Object> properties) {
        List<ILoggingEvent> warnings = startupWarnings(properties);
        assertEquals(1, warnings.size(), () -> "Expected one native modules warning for " + properties + ": " + warnings);
        assertTrue(warnings.getFirst().getFormattedMessage().contains("only one context"), warnings.getFirst()::getFormattedMessage);
    }

    private static void assertNoWarning(Map<String, Object> properties) {
        List<ILoggingEvent> warnings = startupWarnings(properties);
        assertTrue(warnings.isEmpty(), () -> "Expected no native modules warning for " + properties + ": " + warnings);
    }

    /**
     * The native modules warnings the pool logs while the application starts.
     */
    private static List<ILoggingEvent> startupWarnings(Map<String, Object> properties) {
        Logger logger = (Logger) LoggerFactory.getLogger(PythonPool.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (ApplicationContext context = ApplicationContext.run(properties)) {
            assertNotNull(context.getBean(PythonPool.class));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
        return appender.list.stream()
            .filter(event -> event.getLevel() == Level.WARN)
            .filter(event -> event.getFormattedMessage().contains("C extension modules"))
            .toList();
    }
}
