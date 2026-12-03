package io.micronaut.inject.annotation;

import io.micronaut.core.annotation.AnnotationValue;
import org.junit.jupiter.api.Test;

import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultAnnotationMetadataEdgeCasesTest {

    @Retention(RetentionPolicy.RUNTIME)
    @interface StereotypeWithDefault {
        String value() default "default-val";
    }

    @Retention(RetentionPolicy.RUNTIME)
    @interface LateRepeatableContainer {
        LateRepeatable[] value();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(LateRepeatableContainer.class)
    @interface LateRepeatable {
        String value();
    }

    @Test
    void getValueReturnsDefaultWhenAllAnnotationsIsNullAndAnnotationIsInAllStereotypes() {
        String annName = StereotypeWithDefault.class.getName();
        AnnotationMetadataSupport.registerDefaultValues(annName, Map.of("value", "default-val"));

        DefaultAnnotationMetadata metadata = new DefaultAnnotationMetadata(
            null,
            null,
            Map.of(annName, Map.of()),
            null,
            null,
            false
        );

        Optional<String> value = metadata.getValue(annName, "value", String.class);
        assertTrue(value.isPresent());
        assertEquals("default-val", value.get());
    }

    @Test
    void getAnnotationValuesByTypeInvalidatesSnapshotWhenRepeatableRegisteredLater() {
        String containerName = LateRepeatableContainer.class.getName();
        String repeatableName = LateRepeatable.class.getName();

        AnnotationValue<LateRepeatable> entry = AnnotationValue.builder(LateRepeatable.class).value("one").build();
        DefaultAnnotationMetadata metadata = new DefaultAnnotationMetadata(
            Map.of(containerName, Map.of("value", new AnnotationValue<?>[]{entry})),
            null,
            null,
            Map.of(containerName, Map.of("value", new AnnotationValue<?>[]{entry})),
            null,
            false
        );

        // Prime cache before repeatable mapping is registered
        List<AnnotationValue<LateRepeatable>> before = metadata.getAnnotationValuesByType(LateRepeatable.class);
        assertTrue(before.isEmpty());

        AnnotationMetadataSupport.registerRepeatableAnnotations(Map.of(repeatableName, containerName));

        List<AnnotationValue<LateRepeatable>> after = metadata.getAnnotationValuesByType(LateRepeatable.class);
        assertEquals(1, after.size());
        assertEquals("one", after.get(0).stringValue().orElseThrow());
    }
}
