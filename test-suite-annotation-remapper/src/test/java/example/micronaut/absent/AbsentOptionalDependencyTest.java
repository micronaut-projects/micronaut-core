/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package example.micronaut.absent;

import io.micronaut.context.ApplicationContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A bean definition whose optional dependency is absent keeps the failure of its static initializer in a static field.
 * Bean definitions are initialized when the native image is built, so that failure is in the image heap, and its type
 * must be initialized at build time too. Before it was, the native image of these tests failed to build, so only the
 * {@code nativeTest} run is a regression test; on the JVM they pass either way.
 */
class AbsentOptionalDependencyTest {

    @Test
    void theDependencyIsAbsentWhenTheTestsRun() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("example.micronaut.absent.OptionalDependency"));
    }

    @Test
    void theContextSkipsTheBeanOfTheAbsentDependency() {
        try (ApplicationContext context = ApplicationContext.run()) {
            assertNotNull(context.getBean(PresentBean.class));
            assertFalse(context.containsBean(OptionalDependencyUser.class));
            assertFalse(context.findBean(OptionalDependencyUser.class).isPresent());
        }
    }
}
