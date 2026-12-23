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
package io.micronaut.web.router.resource;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.io.ResourceResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StaticResourceConfigurationTest {

    @ParameterizedTest
    @ValueSource(strings = {"classpath:/", "classpath://", "classpath:.", "classpath:./"})
    void theRootOfTheClasspathIsServedWithAWarning(String path) {
        List<ILoggingEvent> events = load(path);

        assertEquals(1, events.size());
        assertEquals(Level.WARN, events.get(0).getLevel());
        assertTrue(events.get(0).getFormattedMessage().contains("[" + path + "]"), events.get(0).getFormattedMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"classpath:public", "classpath:/public", "classpath:.well-known", "classpath:...", "file:/"})
    void otherLocationsAreServedWithoutAWarning(String path) {
        assertEquals(List.of(), load(path));
    }

    @Test
    void thePrefixAloneIsRefused() {
        assertThrows(ConfigurationException.class, () -> load("classpath:"));
    }

    private static List<ILoggingEvent> load(String path) {
        StaticResourceConfiguration configuration = new StaticResourceConfiguration(new ResourceResolver(), null);
        configuration.setPaths(List.of(path));
        Logger logger = (Logger) LoggerFactory.getLogger(StaticResourceConfiguration.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertEquals(1, configuration.getResourceLoaders().size());
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list;
    }
}
