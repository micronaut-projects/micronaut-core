package io.micronaut.jackson.databind;

import io.micronaut.context.ApplicationContext;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonReadOptions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.exc.MismatchedInputException;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Strict read options on the mapper bean, with the deserializers Micronaut registers, such as
 * the ones for introspected types.
 */
class JsonReadOptionsContextTest {

    @Test
    void strictCopyOfTheMapperBeanRejectsConversions() throws IOException {
        try (ApplicationContext context = ApplicationContext.run()) {
            JsonMapper original = context.getBean(JsonMapper.class);
            JsonMapper strict = original.cloneWithReadOptions(JsonReadOptions.strict(8));
            for (String json : List.of("{\"count\":\"1\"}", "{\"limit\":\"1\"}", "{\"level\":1}", "{\"count\":1} {}")) {
                assertThrows(MismatchedInputException.class, () -> strict.readValue(json, Settings.class), json);
            }
            assertEquals(new Settings(1, Optional.of(2), Level.HIGH),
                strict.readValue("{\"count\":1,\"limit\":2,\"level\":\"HIGH\"}", Settings.class));
            assertEquals(new Settings(1, Optional.of(2), Level.HIGH),
                original.readValue("{\"count\":\"1\",\"limit\":\"2\",\"level\":1}", Settings.class));
        }
    }

    @Introspected
    record Settings(int count, Optional<Integer> limit, Level level) {
    }

    enum Level {
        LOW, HIGH
    }
}
