package io.micronaut.inject.configproperties;

import io.micronaut.context.annotation.EachProperty;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Optional;

@EachProperty(value = "configuration-record", list = true)
record DigitsConfigurationRecord(Optional<Map<String, String>> map1, String @Nullable [] hosts1,
                                 @Nullable Endpoint endpoint1) {

    record Endpoint(String host) {
    }
}
