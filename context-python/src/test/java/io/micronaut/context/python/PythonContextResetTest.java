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

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PythonContextRuntime#resetContext()} with context reuse enabled reloads the application modules of the
 * reused context, and only those.
 */
final class PythonContextResetTest {
    @TempDir
    Path sources;

    private Context context;

    @BeforeEach
    void bootstrap() throws IOException {
        PythonContextRuntime.setReuseContext(false);
        PythonContextRuntime.resetContext();
        context = GraalPyContextFactory.bootstrapReusableContext(getClass().getClassLoader());
        context.getBindings(PYTHON).putMember("__reset_test_sources", sources.toString());
        context.eval(PYTHON, "import sys; sys.path.insert(0, __reset_test_sources)");
    }

    @AfterEach
    void close() {
        try {
            PythonContextRuntime.setReuseContext(false);
            PythonContextRuntime.resetContext();
        } finally {
            context.close(true);
        }
    }

    @Test
    void resetReloadsEditedApplicationModulesAndLeavesTheStandardLibraryAlone() throws IOException {
        Files.writeString(sources.resolve("reset_greeting.py"), "MESSAGE = 'first'\n");
        Files.writeString(sources.resolve("reset_consumer.py"), """
            from reset_greeting import MESSAGE

            def message():
                return MESSAGE
            """);
        Files.createDirectories(sources.resolve("reset_package"));
        Files.writeString(sources.resolve("reset_package/__init__.py"), "from .member import VALUE\n");
        Files.writeString(sources.resolve("reset_package/member.py"), "VALUE = 1\n");
        context.eval(PYTHON, """
            import pickle, weakref, micronaut_runtime
            import reset_consumer, reset_package
            __reset_test_identities = (id(pickle), id(pickle.dumps), id(weakref.ref), id(micronaut_runtime.__micronaut_hot_patch))
            """);
        assertEquals("first", context.eval(PYTHON, "reset_consumer.message()").asString());
        assertEquals(1, context.eval(PYTHON, "reset_package.VALUE").asInt());

        // a different size: the bytecode cache compares the size and the modification time of the source
        Files.writeString(sources.resolve("reset_greeting.py"), "MESSAGE = 'second, edited'\n");
        Files.writeString(sources.resolve("reset_package/member.py"), "VALUE = 22\n");
        PythonContextRuntime.resetContext();

        assertEquals("second, edited", context.eval(PYTHON, "import reset_consumer; reset_consumer.message()").asString(),
            "an importer must see the edited module, whatever order the modules were imported in");
        assertEquals(22, context.eval(PYTHON, "import reset_package; reset_package.VALUE").asInt());
        assertEquals("{'a': [1, 2]}", context.eval(PYTHON, """
            import pickle
            str(pickle.loads(pickle.dumps({'a': [1, 2]})))
            """).asString());
        assertTrue(context.eval(PYTHON, """
            import weakref

            class __ResetReferent:
                pass

            __reset_referent = __ResetReferent()
            weakref.ref(__reset_referent)() is __reset_referent
            """).asBoolean());
        assertTrue(context.eval(PYTHON, """
            import pickle, weakref, micronaut_runtime
            __reset_test_identities == (id(pickle), id(pickle.dumps), id(weakref.ref), id(micronaut_runtime.__micronaut_hot_patch))
            """).asBoolean(), "the standard library and the Micronaut runtime modules must not be reloaded");
    }

    @Test
    void aModuleThatFailsToReloadIsImportedAgainWithItsError() throws IOException {
        Files.writeString(sources.resolve("reset_broken.py"), "VALUE = 1\n");
        Files.writeString(sources.resolve("reset_exiting.py"), "VALUE = 1\n");
        Files.writeString(sources.resolve("reset_sound.py"), "VALUE = 1\n");
        context.eval(PYTHON, "import reset_broken, reset_exiting, reset_sound");

        Files.writeString(sources.resolve("reset_broken.py"), "VALUE = (\n");
        Files.writeString(sources.resolve("reset_exiting.py"), "raise SystemExit(3)\n");
        Files.writeString(sources.resolve("reset_sound.py"), "VALUE = 333\n");
        PythonContextRuntime.resetContext();

        assertEquals(333, context.eval(PYTHON, "import reset_sound; reset_sound.VALUE").asInt(),
            "a failure must not stop the other modules from reloading");
        PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, "import reset_broken"));
        assertTrue(failure.getMessage().contains("SyntaxError") || failure.getMessage().contains("never closed"), failure.getMessage());
        assertTrue(context.eval(PYTHON, """
            import sys
            try:
                import reset_exiting
                exited = None
            except SystemExit as e:
                exited = e.code
            exited == 3 and 'reset_exiting' not in sys.modules
            """).asBoolean(), "a module that raised SystemExit must execute again on its next import");
    }

    @Test
    void aModuleDeletedBetweenRunsIsForgotten() throws IOException {
        Files.writeString(sources.resolve("reset_deleted.py"), "VALUE = 1\n");
        context.eval(PYTHON, "import reset_deleted");

        Files.delete(sources.resolve("reset_deleted.py"));
        PythonContextRuntime.resetContext();

        assertTrue(context.eval(PYTHON, "import sys; 'reset_deleted' not in sys.modules").asBoolean());
        PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, "import reset_deleted"));
        assertTrue(failure.getMessage().contains("ModuleNotFoundError") || failure.getMessage().contains("No module named"), failure.getMessage());
    }

    @Test
    void modulesInAnImportCycleReload() throws IOException {
        Files.writeString(sources.resolve("reset_cycle_a.py"), """
            import reset_cycle_b
            VALUE = 'a1'

            def other():
                return reset_cycle_b.VALUE
            """);
        Files.writeString(sources.resolve("reset_cycle_b.py"), """
            import reset_cycle_a
            VALUE = 'b1'

            def other():
                return reset_cycle_a.VALUE
            """);
        context.eval(PYTHON, "import reset_cycle_a");

        Files.writeString(sources.resolve("reset_cycle_a.py"), """
            import reset_cycle_b
            VALUE = 'a22'

            def other():
                return reset_cycle_b.VALUE
            """);
        Files.writeString(sources.resolve("reset_cycle_b.py"), """
            import reset_cycle_a
            VALUE = 'b22'

            def other():
                return reset_cycle_a.VALUE
            """);
        PythonContextRuntime.resetContext();

        assertEquals("b22 a22", context.eval(PYTHON, """
            import reset_cycle_a, reset_cycle_b
            reset_cycle_a.other() + ' ' + reset_cycle_b.other()
            """).asString());
    }

    @Test
    void aFileSystemRootOnTheSysPathIsNoSourceRoot(@TempDir Path elsewhere) throws IOException {
        // a module of a directory the installation directories do not name, imported from its location
        Files.writeString(elsewhere.resolve("reset_elsewhere.py"), "VALUE = 1\n");
        context.getBindings(PYTHON).putMember("__reset_test_elsewhere", elsewhere.resolve("reset_elsewhere.py").toString());
        context.eval(PYTHON, """
            import importlib.util, sys
            __reset_spec = importlib.util.spec_from_file_location('reset_elsewhere', __reset_test_elsewhere)
            __reset_elsewhere = importlib.util.module_from_spec(__reset_spec)
            sys.modules['reset_elsewhere'] = __reset_elsewhere
            __reset_spec.loader.exec_module(__reset_elsewhere)
            sys.path.append('/')
            """);
        try {
            Files.writeString(elsewhere.resolve("reset_elsewhere.py"), "VALUE = 22\n");
            PythonContextRuntime.resetContext();

            assertTrue(context.eval(PYTHON, """
                import sys
                sys.modules.get('reset_elsewhere') is __reset_elsewhere and __reset_elsewhere.VALUE == 1
                """).asBoolean(), "a module outside the source roots must not be reloaded when / is on sys.path");
        } finally {
            context.eval(PYTHON, "import sys; sys.path.remove('/'); sys.modules.pop('reset_elsewhere', None)");
        }
    }
}
