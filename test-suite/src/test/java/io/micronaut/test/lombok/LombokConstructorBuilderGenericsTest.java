package io.micronaut.test.lombok;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import lombok.Builder;
import lombok.Getter;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @see <a href="https://github.com/micronaut-projects/micronaut-core/issues/3451">Issue 3451</a>
 */
class LombokConstructorBuilderGenericsTest {

    private static final List<List<String>> VALUES = List.of(List.of("a", "b"), List.of("c"));

    @Test
    void testConstructorArgumentsKeepNestedGenerics() {
        assertNestedList(BeanIntrospection.getIntrospection(ConstructorBuilder.class).getConstructorArguments()[0]);
        assertNestedList(BeanIntrospection.getIntrospection(CreatorBuilder.class).getConstructorArguments()[0]);
        Argument<?> map = BeanIntrospection.getIntrospection(ConstructorBuilder.class).getConstructorArguments()[1];
        assertEquals(Map.class, map.getType());
        assertNestedList(map.getTypeParameters()[1]);
    }

    @Test
    void testInstantiateAndBuild() {
        BeanIntrospection<ConstructorBuilder> introspection = BeanIntrospection.getIntrospection(ConstructorBuilder.class);
        assertEquals(VALUES, introspection.instantiate(VALUES, Map.of()).getValues());
        assertEquals(VALUES, introspection.builder().with("values", VALUES).with("byName", Map.of()).build().getValues());
    }

    @Test
    void testDeserialize() throws IOException {
        try (ApplicationContext context = ApplicationContext.run()) {
            JsonMapper mapper = context.getBean(JsonMapper.class);
            String json = "{\"values\":[[\"a\",\"b\"],[\"c\"]],\"byName\":{\"x\":[[\"a\",\"b\"],[\"c\"]]}}";
            ConstructorBuilder bean = mapper.readValue(json, ConstructorBuilder.class);
            assertEquals(VALUES, bean.getValues());
            assertEquals(Map.of("x", VALUES), bean.getByName());
            assertEquals(VALUES, mapper.readValue(json, NoBuilder.class).getValues());
            assertEquals(VALUES, mapper.readValue("{\"values\":[[\"a\",\"b\"],[\"c\"]]}", CreatorBuilder.class).getValues());
        }
    }

    private static void assertNestedList(Argument<?> argument) {
        assertEquals("List<List<String>>", argument.getTypeString(true));
    }

    @Getter
    @Introspected
    public static class ConstructorBuilder {
        private final List<List<String>> values;
        private final Map<String, List<List<String>>> byName;

        @Builder
        public ConstructorBuilder(List<List<String>> values, Map<String, List<List<String>>> byName) {
            this.values = values;
            this.byName = byName;
        }
    }

    @Getter
    @Introspected
    public static class CreatorBuilder {
        private final List<List<String>> values;

        @Builder
        @JsonCreator
        CreatorBuilder(@JsonProperty("values") List<List<String>> values) {
            this.values = values;
        }
    }

    @Getter
    @Introspected
    public static class NoBuilder {
        private final List<List<String>> values;
        private final Map<String, List<List<String>>> byName;

        public NoBuilder(List<List<String>> values, Map<String, List<List<String>>> byName) {
            this.values = values;
            this.byName = byName;
        }
    }
}
