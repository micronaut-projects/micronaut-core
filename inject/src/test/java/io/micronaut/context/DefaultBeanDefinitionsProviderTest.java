package io.micronaut.context;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A read of the definitions on a thread of its own has nothing of the caller on the stack that initializes them, and
 * otherwise reads what a read on the calling thread does, or fails as it does.
 */
class DefaultBeanDefinitionsProviderTest {

    @TempDir
    Path directory;

    @Test
    void theCallerIsNotOnTheStackThatInitializesADefinition() throws IOException {
        try (URLClassLoader loader = loaderOf(RecordingDefinition.class)) {
            Thread caller = Thread.currentThread();
            ClassLoader previous = caller.getContextClassLoader();
            caller.setContextClassLoader(loader);
            List<BeanDefinitionReference<?>> references;
            try {
                references = new DefaultBeanDefinitionsProvider(true).provide(loader);
            } finally {
                caller.setContextClassLoader(previous);
            }

            RecordingDefinition definition = references.stream()
                .filter(RecordingDefinition.class::isInstance).map(RecordingDefinition.class::cast).findFirst().orElseThrow();
            assertFalse(definition.callerOnStack);
            // whether the own thread or, as for a read on the calling thread, a worker of the common pool created it
            if (!definition.pooled) {
                assertSame(loader, definition.contextClassLoader);
            }
            assertEquals(names(new DefaultBeanDefinitionsProvider().provide(loader)), names(references));
        }
    }

    @Test
    void aFailureReachesTheCallerAsFromAReadOnItsOwnThread() throws IOException {
        try (URLClassLoader loader = loaderOf(FailingDefinition.class)) {
            Throwable expected = assertThrows(Throwable.class, () -> new DefaultBeanDefinitionsProvider().provide(loader));
            Throwable failure = assertThrows(Throwable.class, () -> new DefaultBeanDefinitionsProvider(true).provide(loader));
            assertSame(expected.getClass(), failure.getClass());
            assertEquals(expected.getMessage(), failure.getMessage());
            assertTrue(failure.getMessage().contains("cannot be created"), failure.getMessage());
        }
    }

    @Test
    void anInterruptedCallerGetsTheDefinitionsAndStaysInterrupted() throws IOException {
        try (URLClassLoader loader = loaderOf(RecordingDefinition.class)) {
            Thread.currentThread().interrupt();
            List<BeanDefinitionReference<?>> references;
            boolean interrupted;
            try {
                references = new DefaultBeanDefinitionsProvider(true).provide(loader);
            } finally {
                interrupted = Thread.interrupted();
            }
            assertTrue(interrupted);
            assertTrue(references.stream().anyMatch(RecordingDefinition.class::isInstance));
        }
    }

    private static List<String> names(List<BeanDefinitionReference<?>> references) {
        return references.stream().map(BeanDefinitionReference::getBeanDefinitionName).toList();
    }

    private URLClassLoader loaderOf(Class<?> definition) throws IOException {
        Path services = Files.createDirectories(directory.resolve("META-INF/micronaut").resolve(BeanDefinitionReference.class.getName()));
        Files.createFile(services.resolve(definition.getName()));
        return new URLClassLoader(new URL[]{directory.toUri().toURL()}, getClass().getClassLoader());
    }

    abstract static class AbstractDefinition extends AbstractInitializableBeanDefinitionAndReference<Object> {

        AbstractDefinition() {
            super(Object.class, null, AnnotationMetadata.EMPTY_METADATA, null, null, null, null, Map.of(),
                AbstractInitializableBeanDefinition.PrecalculatedInfo.SINGLETON);
        }

        @Override
        public BeanDefinition<Object> load() {
            return this;
        }

        @Override
        public Object instantiate(BeanResolutionContext resolutionContext, BeanContext context) {
            return new Object();
        }
    }

    public static final class RecordingDefinition extends AbstractDefinition {

        private final boolean callerOnStack = StackWalker.getInstance().walk(frames ->
            frames.anyMatch(frame -> frame.getClassName().equals(DefaultBeanDefinitionsProviderTest.class.getName())));
        private final boolean pooled = Thread.currentThread() instanceof java.util.concurrent.ForkJoinWorkerThread;
        private final ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();

        public RecordingDefinition() {
        }
    }

    public static final class FailingDefinition extends AbstractDefinition {

        public FailingDefinition() {
            throw new IllegalStateException("The definition cannot be created");
        }
    }
}
