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
package io.micronaut.python.processing;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Nullable;
import org.graalvm.polyglot.Source;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Pytest's assertion rewriting applied to the runtime tree of the test modules.
 *
 * <p>Pytest rewrites the {@code assert} statements of a test module when it imports the module, so a
 * failing assertion explains its operands ({@code assert 7 == 6 / + where 7 = sum([1, 2, 3])}). Its
 * import hook compiles the source again, which would replace the bytecode the processor maps for a
 * module (see {@code MicronautRuntimeTransformer}), so a test run of Python sources processed by
 * Micronaut runs pytest with {@code --assert=plain}. Instead, the processor applies pytest's rewriting
 * to the runtime tree it compiles the bytecode from, which then carries both.</p>
 *
 * <p>The rewriting is requested with {@link #OPTION}, naming the directories pytest is installed in
 * (the {@code site-packages} of the environment the tests run in), and applies to the modules pytest
 * collects by default: {@code test_*.py}, {@code *_test.py} and {@code conftest.py}. A module matched
 * only by a custom {@code python_files} setting keeps plain asserts. The processor's Python context
 * reads no host files, so pytest and the packages it imports are imported from those directories
 * through a finder that reads only files under them, installed only while pytest is imported. When
 * pytest cannot be imported the asserts are left as they are, and when rewriting a module fails its
 * asserts are left as they are with a warning.</p>
 *
 * @since 5.3.0
 */
@Internal
final class PytestAssertionRewriting {
    /**
     * The compiler option naming the directories, separated by the platform path separator, that
     * pytest is imported from to rewrite the {@code assert} statements of the test modules
     * ({@code test_*.py}, {@code *_test.py} and {@code conftest.py}) in their runtime bytecode. A tool
     * sets it when it processes test sources; unset, no assertion is rewritten.
     */
    static final String OPTION = "micronaut.python.pytest.path";

    /**
     * Defines {@code _mn_pytest_rewrite_asserts(roots)}, which returns pytest's {@code rewrite_asserts},
     * or {@code None} when pytest does not import from the roots. Modules of the standard library are
     * never taken from the roots, and a submodule is only when its package was. The finder is on
     * {@code sys.meta_path} only while pytest is imported.
     */
    static final Source SOURCE = Source.newBuilder(PythonAstParser.PYTHON, """
        import sys as _mn_pytest_sys

        class _MnPytestLoader:
            def __init__(self, source):
                self.source = source

            def create_module(self, spec):
                return None

            def exec_module(self, module):
                exec(compile(self.source, module.__spec__.origin, 'exec', dont_inherit=True), module.__dict__)

        class _MnPytestFinder:
            def __init__(self, read, roots):
                self.read = read
                self.roots = roots

            def find_spec(self, name, path=None, target=None):
                import importlib.util
                parent, _, last = name.rpartition('.')
                if parent:
                    package = _mn_pytest_sys.modules.get(parent)
                    if package is None or not isinstance(getattr(package.__spec__, 'loader', None), _MnPytestLoader):
                        return None
                    directories = package.__spec__.submodule_search_locations or []
                elif name in _mn_pytest_sys.stdlib_module_names or name in _mn_pytest_sys.builtin_module_names:
                    return None
                else:
                    directories = self.roots
                for directory in directories:
                    for candidate, package in ((directory + '/' + last + '/__init__.py', True), (directory + '/' + last + '.py', False)):
                        source = self.read(candidate)
                        if source is not None:
                            return importlib.util.spec_from_file_location(
                                name, candidate, loader=_MnPytestLoader(str(source)),
                                submodule_search_locations=[directory + '/' + last] if package else None
                            )
                return None

        _mn_pytest_rewriters = {}

        def _mn_pytest_rewrite_asserts(roots, read):
            roots = tuple(str(root) for root in roots)
            if roots not in _mn_pytest_rewriters:
                # the finder is installed only while pytest is imported, so no later import is served from the roots
                finder = _MnPytestFinder(read, roots)
                _mn_pytest_sys.meta_path.insert(0, finder)
                try:
                    from _pytest.assertion.rewrite import rewrite_asserts
                except Exception:
                    rewrite_asserts = None
                finally:
                    _mn_pytest_sys.meta_path.remove(finder)
                _mn_pytest_rewriters[roots] = rewrite_asserts
            return _mn_pytest_rewriters[roots]
        """, "micronaut-pytest-rewrite.py").cached(true).buildLiteral();

    private PytestAssertionRewriting() {
    }

    /**
     * The directories an {@link #OPTION} value names.
     *
     * @param value The option value
     * @return The directories, none when the option is unset or blank
     */
    static List<Path> roots(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(File.pathSeparator))
            .map(String::trim)
            .filter(root -> !root.isEmpty())
            .map(root -> Path.of(root).toAbsolutePath().normalize())
            .toList();
    }

    /**
     * Whether pytest collects a module of this file name by default ({@code python_files}).
     *
     * @param source The source
     * @return Whether it is a test module
     */
    static boolean isTestModule(Source source) {
        if (source.getPath() == null) {
            return false;
        }
        String name = Path.of(source.getPath()).getFileName().toString();
        return name.equals("conftest.py")
            || name.startsWith("test_") && name.endsWith(".py")
            || name.endsWith("_test.py");
    }

    /**
     * Reads the source of a module under one of the roots, for the finder of the Python context.
     *
     * @param roots The roots
     * @return The reader, giving null for a file that is not a readable file under a root
     */
    static Function<String, String> reader(List<Path> roots) {
        return file -> {
            Path path = Path.of(file).toAbsolutePath().normalize();
            if (roots.stream().noneMatch(path::startsWith) || !Files.isRegularFile(path)) {
                return null;
            }
            try {
                return Files.readString(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
                return null;
            }
        };
    }
}
