package example.micronaut;

import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bean definition of {@link CacheManagerListener} refers to the JCache API, which is not on the runtime classpath.
 */
class OptionalDependencyTest {

    @Test
    void theBeansOfAMissingOptionalDependencyAreSkipped() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("javax.cache.CacheManager"));
        try (ApplicationContext context = ApplicationContext.run()) {
            assertTrue(context.isRunning());
        }
    }
}
