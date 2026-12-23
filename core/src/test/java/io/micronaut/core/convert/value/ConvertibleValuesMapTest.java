package io.micronaut.core.convert.value;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConvertibleValuesMapTest {

    @Test
    void subclassOverridingNamesIsNotTreatedAsEmptyWhenBackingMapIsEmpty() {
        ConvertibleValuesMap<String> values = new ConvertibleValuesMap<>(Collections.emptyMap()) {
            @Override
            public Set<String> names() {
                return Set.of("computed");
            }
        };

        assertFalse(values.isEmpty());
        assertTrue(new ConvertibleValuesMap<>(Collections.emptyMap()).isEmpty());
    }
}
