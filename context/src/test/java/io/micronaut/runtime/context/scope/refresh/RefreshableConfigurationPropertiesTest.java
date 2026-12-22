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
package io.micronaut.runtime.context.scope.refresh;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Requires;
import io.micronaut.runtime.context.scope.Refreshable;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefreshableConfigurationPropertiesTest {

    private static final String SPEC = "RefreshableConfigurationPropertiesTest";
    private static final String PREFIX = "dummy-configuration";
    private static final String COLOR_KEY = PREFIX + ".color";

    // https://github.com/micronaut-projects/micronaut-core/issues/14801
    @Test
    void injectedConfigurationReflectsImportedPropertyChanges(@TempDir Path directory) throws IOException {
        Path colors = directory.resolve("colors.properties");
        Files.writeString(directory.resolve("application.properties"),
            "micronaut.config.import[0]=file://colors.properties\n");
        Files.writeString(colors, COLOR_KEY + "=white\n");

        try (ApplicationContext context = ApplicationContext.builder()
            .overrideConfigLocations("file:" + directory)
            .properties(Map.of("spec.name", SPEC))
            .start()) {
            ColorReader reader = context.getBean(ColorReader.class);
            assertEquals("white", reader.plainColor());
            assertEquals("white", reader.refreshableColor());

            Files.writeString(colors, COLOR_KEY + "=blue\n");
            Map<String, Object> changes = context.getEnvironment().refreshAndDiff();
            assertTrue(changes.containsKey(COLOR_KEY), "The imported color should appear in the refresh diff");
            context.publishEvent(new RefreshEvent(changes));

            assertEquals("blue", context.getEnvironment().getRequiredProperty(COLOR_KEY, String.class));
            assertEquals("blue", reader.plainColor(), "Injected configuration without refresh scope");
            String injectedColor = reader.refreshableColor();
            assertEquals("blue", context.getBean(RefreshableColors.class).getColor(), "Fresh lookup");
            assertEquals("blue", injectedColor, "Previously injected refreshable configuration");
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @Singleton
    static class ColorReader {
        private final PlainColors plain;
        private final RefreshableColors refreshable;

        ColorReader(PlainColors plain, RefreshableColors refreshable) {
            this.plain = plain;
            this.refreshable = refreshable;
        }

        String plainColor() {
            return plain.getColor();
        }

        String refreshableColor() {
            return refreshable.getColor();
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @ConfigurationProperties(PREFIX)
    public static class PlainColors {
        private String color;

        public String getColor() {
            return color;
        }

        public void setColor(String color) {
            this.color = color;
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @Refreshable
    @ConfigurationProperties(PREFIX)
    public static class RefreshableColors {
        private String color;

        public String getColor() {
            return color;
        }

        public void setColor(String color) {
            this.color = color;
        }
    }
}
