package io.micronaut.inject.configproperties;

import io.micronaut.context.annotation.ConfigurationProperties;

import java.util.Map;
import java.util.Optional;

@ConfigurationProperties("configuration-record")
record DigitsConfigurationRecord(Optional<Map<String, String>> map1) {
}
