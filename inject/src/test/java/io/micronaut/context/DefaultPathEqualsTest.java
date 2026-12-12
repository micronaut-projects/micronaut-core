package io.micronaut.context;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class DefaultPathEqualsTest {

    @Test
    void defaultPathEqualsOtherDefaultPathButNotPlainArrayDeque() {
        try (ApplicationContext context = ApplicationContext.run();
             DefaultBeanResolutionContext ctx1 = new DefaultBeanResolutionContext(context, null);
             DefaultBeanResolutionContext ctx2 = new DefaultBeanResolutionContext(context, null)) {

            BeanResolutionContext.Path path1 = ctx1.getPath();
            BeanResolutionContext.Path path2 = ctx2.getPath();
            ArrayDeque<BeanResolutionContext.Segment<?, ?>> deque = new ArrayDeque<>(path1);

            assertEquals(path1, path2);
            assertEquals(path1.hashCode(), path2.hashCode());
            assertNotEquals(path1, deque);
            assertNotEquals(deque, path1);
        }
    }
}
