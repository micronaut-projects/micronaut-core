package io.micronaut.test.lombok.copyable;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Singleton;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;

@Singleton
@Getter
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
class FieldDefaultsPropertyConsumer {

    @Property(name = "lombok.copyable.value", defaultValue = "x")
    String value;
}
