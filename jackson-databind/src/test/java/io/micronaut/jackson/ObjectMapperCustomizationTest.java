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
package io.micronaut.jackson;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.Introspected;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Settings an application applies to the Jackson mapper have to reach introspected types.
 *
 * @see <a href="https://github.com/micronaut-projects/micronaut-core/issues/10298">#10298</a>
 */
class ObjectMapperCustomizationTest {

    private static final String JSON = "{\"values\":[\"a\",null,\"b\"]}";
    private static final List<String> EXPECTED = List.of("a", "b");

    @Test
    void builderListenerWithIntrospectionCreators() throws IOException {
        assertNullContentSkipped("listener", true);
    }

    @Test
    void builderListenerWithoutIntrospectionCreators() throws IOException {
        assertNullContentSkipped("listener", false);
    }

    @Test
    void replacedFactoryWithIntrospectionCreators() throws IOException {
        assertNullContentSkipped("factory", true);
    }

    @Test
    void replacedFactoryWithoutIntrospectionCreators() throws IOException {
        assertNullContentSkipped("factory", false);
    }

    private static void assertNullContentSkipped(String customization, boolean introspectionCreators) throws IOException {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "spec.name", "ObjectMapperCustomizationTest",
            "customization", customization,
            "jackson.bean-introspection-creators", introspectionCreators))) {

            ObjectMapper objectMapper = context.getBean(ObjectMapper.class);
            assertEquals(EXPECTED, objectMapper.readValue(JSON, RecordBean.class).values());
            assertEquals(EXPECTED, objectMapper.readValue(JSON, CreatorBean.class).getValues());
            assertEquals(EXPECTED, objectMapper.readValue(JSON, SetterBean.class).getValues());

            // the mapper used to bind HTTP bodies
            io.micronaut.json.JsonMapper jsonMapper = context.getBean(io.micronaut.json.JsonMapper.class);
            assertEquals(EXPECTED, jsonMapper.readValue(JSON, RecordBean.class).values());
        }
    }

    private static JsonMapper.Builder skipNullContent(JsonMapper.Builder builder) {
        return builder.changeDefaultNullHandling(old -> JsonSetter.Value.construct(Nulls.DEFAULT, Nulls.SKIP));
    }

    @Introspected
    record RecordBean(List<String> values) {
    }

    @Introspected
    static class CreatorBean {
        private final List<String> values;

        @JsonCreator
        CreatorBean(@JsonProperty("values") List<String> values) {
            this.values = values;
        }

        public List<String> getValues() {
            return values;
        }
    }

    @Introspected
    static class SetterBean {
        private List<String> values;

        public List<String> getValues() {
            return values;
        }

        public void setValues(List<String> values) {
            this.values = values;
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "ObjectMapperCustomizationTest")
    @Requires(property = "customization", value = "listener")
    static class BuilderListener implements BeanCreatedEventListener<JsonMapper.Builder> {
        @Override
        public JsonMapper.Builder onCreated(BeanCreatedEvent<JsonMapper.Builder> event) {
            return skipNullContent(event.getBean());
        }
    }

    @Factory
    @Replaces(factory = ObjectMapperFactory.class)
    @Requires(property = "spec.name", value = "ObjectMapperCustomizationTest")
    @Requires(property = "customization", value = "factory")
    static class CustomObjectMapperFactory extends ObjectMapperFactory {
        @Override
        @Prototype
        @Replaces(value = JsonMapper.Builder.class, factory = ObjectMapperFactory.class)
        public JsonMapper.Builder jsonMapperBuilder(@Nullable JacksonConfiguration jacksonConfiguration,
                                                    @Nullable JsonFactory jsonFactory) {
            return skipNullContent(super.jsonMapperBuilder(jacksonConfiguration, jsonFactory));
        }
    }
}
