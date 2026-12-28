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
package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The modules the compiler copied from the main and test source sets into the virtual file system are named
 * after their files in the project when {@code graalpy.context.source-roots} lists the source directories, as
 * the development tools do.
 */
class PythonSourceRootsIntegrationTest {

    @Test
    void theModulesOfBothSourceSetsAreNamedAfterTheirFiles() {
        // the tests run in the project directory
        Path main = Path.of("src/main/python").toAbsolutePath();
        Path test = Path.of("src/test/python").toAbsolutePath();
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            GraalPyContextConfiguration.SOURCE_ROOTS_PROPERTY, List.of(main.toString(), test.toString())
        ))) {
            Context context = applicationContext.getBean(Context.class);
            assertEquals(main.resolve("micronaut/docs/sourceroots/greeting_service.py").toString(), context.eval(PythonContextRuntime.PYTHON, """
                from micronaut.docs.sourceroots.greeting_service import GreetingService
                GreetingService.greet.__code__.co_filename
                """).asString());
            assertEquals(test.resolve("example/another.py").toString(), context.eval(PythonContextRuntime.PYTHON, """
                from example.another import AnotherService
                AnotherService.say_hello.__code__.co_filename
                """).asString());
        }
    }
}
