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
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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

    @Test
    void generatedCodeResolvesTheReloadedClass() throws IOException {
        Files.writeString(sources.resolve("reset_bridge.py"), """
            class Greeter:
                def greet(self):
                    return 'hello'
            """);
        var greeter = new PythonContextRuntime.PythonClassReference(
            "reset_bridge", "Greeter", new String[0], "Greeter", "class-instance:reset_bridge.Greeter");
        // the class cache and the allocation factory bound to the class, warmed before the edit
        assertEquals("hello", PythonContextRuntime.newInstance(context, greeter).invokeMember("greet").asString());
        assertEquals("hello", PythonContextRuntime.newUninitializedInstance(context, greeter).invokeMember("greet").asString());

        Files.writeString(sources.resolve("reset_bridge.py"), """
            class Greeter:
                def greet(self):
                    return 'hello, edited'
            """);
        PythonContextRuntime.resetContext();

        Value reloaded = context.eval(PYTHON, "import reset_bridge; reset_bridge.Greeter");
        assertEquals(reloaded, PythonContextRuntime.findClass(greeter, context));
        assertEquals("hello, edited", PythonContextRuntime.newInstance(context, greeter).invokeMember("greet").asString());
        Value uninitialized = PythonContextRuntime.newUninitializedInstance(context, greeter);
        assertEquals(reloaded, uninitialized.getMetaObject());
        assertEquals("hello, edited", uninitialized.invokeMember("greet").asString());
    }

    @Test
    void aModuleReloadsAfterTheModulesItsFunctionsImportWhileItExecutes() throws IOException {
        Files.writeString(sources.resolve("reset_config.py"), "SETTING = 'one'\n");
        Files.writeString(sources.resolve("reset_loader.py"), """
            def load():
                from reset_config import SETTING
                return SETTING
            """);
        Files.writeString(sources.resolve("reset_caller.py"), """
            from reset_loader import load
            VALUE = load()
            """);
        // reset_config precedes reset_caller in sys.modules, so the reverse order alone reloads the caller first
        context.eval(PYTHON, "import reset_config, reset_caller");

        Files.writeString(sources.resolve("reset_config.py"), "SETTING = 'three'\n");
        PythonContextRuntime.resetContext();

        assertEquals("three", context.eval(PYTHON, "import reset_caller; reset_caller.VALUE").asString());
    }

    @Test
    void aModuleReloadsFromItsSourceWhenItsBytecodeCacheLooksCurrent() throws IOException {
        Path module = sources.resolve("reset_cached.py");
        Files.writeString(module, "VALUE = 'aa'\n");
        context.getBindings(PYTHON).putMember("__reset_test_module", module.toString());
        assertTrue(context.eval(PYTHON, """
            import importlib.util, os, py_compile
            py_compile.compile(__reset_test_module, doraise=True)
            import reset_cached
            os.path.exists(importlib.util.cache_from_source(__reset_test_module)) and reset_cached.VALUE == 'aa'
            """).asBoolean());
        FileTime modified = Files.getLastModifiedTime(module);

        // the same size and modification time: the bytecode cache of the first version still looks current
        Files.writeString(module, "VALUE = 'bb'\n");
        Files.setLastModifiedTime(module, modified);
        PythonContextRuntime.resetContext();

        assertEquals("bb", context.eval(PYTHON, "import reset_cached; reset_cached.VALUE").asString());
        assertEquals("SourceFileLoader", context.eval(PYTHON, "type(reset_cached.__loader__).__name__").asString());
    }

    @Test
    void aModuleRegisteredUnderTwoNamesReloadsOnce() throws IOException {
        Files.writeString(sources.resolve("reset_counted.py"), """
            import builtins
            builtins.__reset_test_executions = getattr(builtins, '__reset_test_executions', 0) + 1
            """);
        context.eval(PYTHON, """
            import sys, reset_counted
            sys.modules['reset_counted_alias'] = reset_counted
            """);

        PythonContextRuntime.resetContext();
        assertEquals(2, context.eval(PYTHON, "import builtins; builtins.__reset_test_executions").asInt());

        Files.writeString(sources.resolve("reset_counted.py"), "raise RuntimeError('broken on purpose')\n");
        PythonContextRuntime.resetContext();
        assertTrue(context.eval(PYTHON, """
            import sys
            'reset_counted' not in sys.modules and 'reset_counted_alias' not in sys.modules
            """).asBoolean(), "a module that failed to reload must be forgotten under every name");
    }

    @Test
    void anImportInAnUncalledFunctionDoesNotReverseAnImportMadeWhileExecuting() throws IOException {
        Files.writeString(sources.resolve("reset_provider.py"), """
            VALUE = 'p1'

            def unused():
                import reset_consumer
            """);
        Files.writeString(sources.resolve("reset_consumer.py"), "from reset_provider import VALUE\n");
        Files.writeString(sources.resolve("reset_third.py"), "import reset_provider\n");
        // sys.modules holds reset_consumer, reset_provider, then reset_third: the reverse order starts at reset_third
        context.eval(PYTHON, "import reset_consumer, reset_third");

        Files.writeString(sources.resolve("reset_provider.py"), """
            VALUE = 'p22'

            def unused():
                import reset_consumer
            """);
        PythonContextRuntime.resetContext();

        assertEquals("p22", context.eval(PYTHON, "import reset_consumer; reset_consumer.VALUE").asString());
    }

    @Test
    void theImportAfterAFailedReloadReadsTheSourceWhenItsBytecodeCacheLooksCurrent() throws IOException {
        Path module = sources.resolve("reset_cached_broken.py");
        Files.writeString(module, "VALUE = 'bb'\n");
        context.getBindings(PYTHON).putMember("__reset_test_module", module.toString());
        context.eval(PYTHON, """
            import py_compile
            py_compile.compile(__reset_test_module, doraise=True)
            import reset_cached_broken
            """);
        FileTime modified = Files.getLastModifiedTime(module);

        // a syntax error of the same size and modification time as the version the bytecode cache holds
        Files.writeString(module, "VALUE = (bb'\n");
        Files.setLastModifiedTime(module, modified);
        PythonContextRuntime.resetContext();

        PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, "import reset_cached_broken"));
        assertTrue(failure.getMessage().contains("SyntaxError") || failure.getMessage().contains("unterminated"), failure.getMessage());
    }

    @Test
    void anImportForTypeCheckersOnlyDoesNotOrderTheReload() throws IOException {
        Files.writeString(sources.resolve("reset_tc_provider.py"), """
            from typing import TYPE_CHECKING
            if TYPE_CHECKING:
                import reset_tc_consumer
            VALUE = 'p1'
            """);
        Files.writeString(sources.resolve("reset_tc_helper.py"), """
            def load():
                from reset_tc_provider import VALUE
                return VALUE
            """);
        Files.writeString(sources.resolve("reset_tc_consumer.py"), """
            from reset_tc_helper import load
            VALUE = load()
            """);
        context.eval(PYTHON, "import reset_tc_consumer, reset_tc_provider");

        Files.writeString(sources.resolve("reset_tc_provider.py"), """
            from typing import TYPE_CHECKING
            if TYPE_CHECKING:
                import reset_tc_consumer
            VALUE = 'p22'
            """);
        PythonContextRuntime.resetContext();

        assertEquals("p22 p22", context.eval(PYTHON, """
            import reset_tc_consumer, reset_tc_provider
            reset_tc_provider.VALUE + ' ' + reset_tc_consumer.VALUE
            """).asString());
    }

    @Test
    void aModuleThatFailedToReloadImportsFromItsSourceWhenItsBytecodeCacheCannotBeRemoved() throws IOException {
        assumeTrue(Files.getFileAttributeView(sources, PosixFileAttributeView.class) != null);
        Path module = sources.resolve("reset_read_only_cache.py");
        Files.writeString(module, "VALUE = 'bb'\n");
        context.getBindings(PYTHON).putMember("__reset_test_module", module.toString());
        Path cache = Path.of(context.eval(PYTHON, """
            import importlib.util, os, py_compile
            py_compile.compile(__reset_test_module, doraise=True)
            import reset_read_only_cache
            importlib.util.cache_from_source(__reset_test_module)
            """).asString());
        assertTrue(Files.exists(cache));
        FileTime modified = Files.getLastModifiedTime(module);
        Path cacheDirectory = cache.getParent();
        Files.setPosixFilePermissions(cacheDirectory, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            // a superuser writes to a read-only directory
            assumeTrue(!Files.isWritable(cacheDirectory));
            // a syntax error of the same size and modification time as the version the cache holds
            Files.writeString(module, "VALUE = (bb'\n");
            Files.setLastModifiedTime(module, modified);
            PythonContextRuntime.resetContext();

            assertTrue(Files.exists(cache), "the cache of the earlier version must still be there");
            PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval(PYTHON, "import reset_read_only_cache"));
            assertTrue(failure.getMessage().contains("SyntaxError") || failure.getMessage().contains("unterminated"), failure.getMessage());

            Files.writeString(module, "VALUE = 'fixed'\n");
            assertEquals("fixed SourceFileLoader", context.eval(PYTHON, """
                import reset_read_only_cache
                reset_read_only_cache.VALUE + ' ' + type(reset_read_only_cache.__loader__).__name__
                """).asString());
        } finally {
            Files.setPosixFilePermissions(cacheDirectory, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    @Test
    void aResetDoesNotNeedTheHotPatchModule() throws IOException {
        Files.writeString(sources.resolve("reset_without_hot_patch.py"), "VALUE = 1\n");
        // a context whose Python path does not serve micronaut_hot_patch, which only a hot patch registers otherwise
        context.eval(PYTHON, """
            import sys, reset_without_hot_patch
            __reset_test_hot_patch = sys.modules.pop('micronaut_hot_patch', None)
            sys.modules['micronaut_hot_patch'] = None
            """);
        try {
            Files.writeString(sources.resolve("reset_without_hot_patch.py"), "VALUE = 22\n");
            PythonContextRuntime.resetContext();

            assertEquals(22, context.eval(PYTHON, "import reset_without_hot_patch; reset_without_hot_patch.VALUE").asInt());
        } finally {
            context.eval(PYTHON, """
                import sys
                del sys.modules['micronaut_hot_patch']
                if __reset_test_hot_patch is not None:
                    sys.modules['micronaut_hot_patch'] = __reset_test_hot_patch
                """);
        }
    }

    @Test
    void anImporterThatHandlesTheErrorOfAModuleThatFailedToReloadReloads() throws IOException {
        Files.writeString(sources.resolve("reset_fragile.py"), "VALUE = 1\n");
        Files.writeString(sources.resolve("reset_guarded.py"), """
            try:
                import reset_fragile
                ERROR = None
            except ValueError as e:
                ERROR = str(e)
            """);
        context.eval(PYTHON, "import reset_guarded");

        Files.writeString(sources.resolve("reset_fragile.py"), "raise ValueError('original failure')\n");
        PythonContextRuntime.resetContext();

        assertEquals("original failure", context.eval(PYTHON, """
            import sys
            sys.modules['reset_guarded'].ERROR
            """).asString(), "the importer must see the module's own error and reload");
    }

    @Test
    void aTypingAttributeGuardDoesNotOrderTheReload() throws IOException {
        Files.writeString(sources.resolve("reset_attr_provider.py"), """
            import typing
            if typing.TYPE_CHECKING:
                import reset_attr_consumer
            VALUE = 'p1'
            """);
        Files.writeString(sources.resolve("reset_attr_helper.py"), """
            def load():
                from reset_attr_provider import VALUE
                return VALUE
            """);
        Files.writeString(sources.resolve("reset_attr_consumer.py"), """
            from reset_attr_helper import load
            VALUE = load()
            """);
        context.eval(PYTHON, "import reset_attr_consumer, reset_attr_provider");

        Files.writeString(sources.resolve("reset_attr_provider.py"), """
            import typing
            if typing.TYPE_CHECKING:
                import reset_attr_consumer
            VALUE = 'p22'
            """);
        PythonContextRuntime.resetContext();

        assertEquals("p22 p22", context.eval(PYTHON, """
            import reset_attr_consumer, reset_attr_provider
            reset_attr_provider.VALUE + ' ' + reset_attr_consumer.VALUE
            """).asString());
    }

    @Test
    void aTypeCheckingAliasOfAFunctionDoesNotHideAModuleImport() throws IOException {
        Files.writeString(sources.resolve("reset_scope_provider.py"), "VALUE = 'p1'\n");
        Files.writeString(sources.resolve("reset_scope_consumer.py"), """
            enabled = True

            def helper():
                from typing import TYPE_CHECKING as enabled
                return enabled

            if enabled:
                from reset_scope_provider import VALUE
            """);
        // the provider first in sys.modules: the reverse order alone reloads the consumer first
        context.eval(PYTHON, "import reset_scope_provider, reset_scope_consumer");

        Files.writeString(sources.resolve("reset_scope_provider.py"), "VALUE = 'p22'\n");
        PythonContextRuntime.resetContext();

        assertEquals("p22", context.eval(PYTHON, "import reset_scope_consumer; reset_scope_consumer.VALUE").asString());
    }

    @Test
    void aParameterNamedLikeAFalseGlobalGuardsAnImportThatRuns() throws IOException {
        Files.writeString(sources.resolve("reset_param_provider.py"), "VALUE = 'p1'\n");
        Files.writeString(sources.resolve("reset_param_consumer.py"), """
            enabled = False

            def load(enabled):
                if enabled:
                    from reset_param_provider import VALUE
                    return VALUE

            VALUE = load(True)
            """);
        // the provider first in sys.modules: the reverse order alone reloads the consumer first
        context.eval(PYTHON, "import reset_param_provider, reset_param_consumer");

        Files.writeString(sources.resolve("reset_param_provider.py"), "VALUE = 'p22'\n");
        PythonContextRuntime.resetContext();

        assertEquals("p22", context.eval(PYTHON, "import reset_param_consumer; reset_param_consumer.VALUE").asString());
    }

    @Test
    void aMethodReadsTheGlobalGuardRatherThanItsClassAttribute() throws IOException {
        Files.writeString(sources.resolve("reset_method_provider.py"), "VALUE = 'p1'\n");
        Files.writeString(sources.resolve("reset_method_consumer.py"), """
            enabled = True

            class Loader:
                enabled = False

                def load(self):
                    if enabled:
                        from reset_method_provider import VALUE
                        return VALUE

            VALUE = Loader().load()
            """);
        // the provider first in sys.modules: the reverse order alone reloads the consumer first
        context.eval(PYTHON, "import reset_method_provider, reset_method_consumer");

        Files.writeString(sources.resolve("reset_method_provider.py"), "VALUE = 'p22'\n");
        PythonContextRuntime.resetContext();

        assertEquals("p22", context.eval(PYTHON, "import reset_method_consumer; reset_method_consumer.VALUE").asString());
    }

    @Test
    void aGuardAStarImportMayRebindOrdersTheReload() throws IOException {
        Files.writeString(sources.resolve("reset_star_flags.py"), "enabled = True\nTYPE_CHECKING = True\n");
        Files.writeString(sources.resolve("reset_star_provider.py"), "VALUE = 1\n");
        Files.writeString(sources.resolve("reset_star_consumer.py"), """
            enabled = False
            from reset_star_flags import *
            if enabled:
                from reset_star_provider import VALUE
            """);
        Files.writeString(sources.resolve("reset_star_checked.py"), """
            from typing import TYPE_CHECKING
            from reset_star_flags import *
            if TYPE_CHECKING:
                from reset_star_provider import VALUE
            """);
        // the provider first in sys.modules: the reverse order alone reloads the consumers first
        context.eval(PYTHON, "import reset_star_provider, reset_star_consumer, reset_star_checked");

        Files.writeString(sources.resolve("reset_star_provider.py"), "VALUE = 22\n");
        PythonContextRuntime.resetContext();

        assertEquals("22 22", context.eval(PYTHON, """
            import reset_star_consumer, reset_star_checked
            f'{reset_star_consumer.VALUE} {reset_star_checked.VALUE}'
            """).asString());
    }

    @Test
    void aModuleLevelAliasOfTypeCheckingDoesNotOrderTheReload() throws IOException {
        for (String guard : new String[] {"from typing import TYPE_CHECKING as TC\nif TC:", "import typing as t\nif t.TYPE_CHECKING:"}) {
            String suffix = guard.startsWith("from") ? "from" : "import";
            String provider = "reset_tc_alias_provider_" + suffix;
            String helper = "reset_tc_alias_helper_" + suffix;
            String consumer = "reset_tc_alias_consumer_" + suffix;
            Files.writeString(sources.resolve(provider + ".py"), guard + "\n    import " + consumer + "\nVALUE = 'p1'\n");
            Files.writeString(sources.resolve(helper + ".py"), "def load():\n    from " + provider + " import VALUE\n    return VALUE\n");
            Files.writeString(sources.resolve(consumer + ".py"), "from " + helper + " import load\nVALUE = load()\n");
            context.eval(PYTHON, "import " + consumer + ", " + provider);

            Files.writeString(sources.resolve(provider + ".py"), guard + "\n    import " + consumer + "\nVALUE = 'p22'\n");
            PythonContextRuntime.resetContext();

            assertEquals("p22 p22", context.eval(PYTHON, "import " + consumer + ", " + provider + "\n"
                + provider + ".VALUE + ' ' + " + consumer + ".VALUE").asString(), guard);
        }
    }
}
