package io.micronaut.inject.annotation;

import io.micronaut.core.annotation.AnnotationValue;
import org.junit.jupiter.api.Test;

import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    @Retention(RetentionPolicy.RUNTIME)
    @interface ConcurrentRepeatableContainer {
        ConcurrentRepeatable[] value();
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(ConcurrentRepeatableContainer.class)
    @interface ConcurrentRepeatable {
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

    @Test
    void readersOverlappingRepeatableRegistrationSeeTheOccurrencesOnceItIsDone() throws Exception {
        String containerName = ConcurrentRepeatableContainer.class.getName();
        String repeatableName = ConcurrentRepeatable.class.getName();
        AnnotationValue<ConcurrentRepeatable> entry = AnnotationValue.builder(ConcurrentRepeatable.class).value("one").build();
        DefaultAnnotationMetadata metadata = new DefaultAnnotationMetadata(
            Map.of(containerName, Map.of("value", new AnnotationValue<?>[]{entry})),
            null,
            null,
            Map.of(containerName, Map.of("value", new AnnotationValue<?>[]{entry})),
            null,
            false
        );
        assertTrue(metadata.getAnnotationValuesByType(ConcurrentRepeatable.class).isEmpty());

        int readers = Math.max(2, Runtime.getRuntime().availableProcessors());
        ExecutorService executor = Executors.newFixedThreadPool(readers);
        AtomicBoolean registered = new AtomicBoolean();
        AtomicReference<String> failure = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(readers);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < readers; i++) {
                futures.add(executor.submit(() -> {
                    started.countDown();
                    int lookupsAfterRegistration = 0;
                    while (lookupsAfterRegistration < 1000 && !Thread.currentThread().isInterrupted()) {
                        boolean done = registered.get();
                        int size = metadata.getAnnotationValuesByType(ConcurrentRepeatable.class).size();
                        if (done) {
                            if (size != 1) {
                                failure.compareAndSet(null, "a lookup after the registration found " + size + " occurrences");
                                return;
                            }
                            lookupsAfterRegistration++;
                        }
                    }
                }));
            }
            assertTrue(started.await(10, TimeUnit.SECONDS));
            AnnotationMetadataSupport.registerRepeatableAnnotations(Map.of(repeatableName, containerName));
            registered.set(true);
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
        assertNull(failure.get());
        assertEquals(1, metadata.getAnnotationValuesByType(ConcurrentRepeatable.class).size());
    }
}
