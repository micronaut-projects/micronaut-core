package io.micronaut.python.processing;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.python.compiler.PythonBytecodeCompiler;
import io.micronaut.python.processing.diagnostic.PythonDiagnostic;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Pytest's assertion rewriting of the runtime tree of test modules, with the pytest the system property
 * {@code micronaut.test.pytest.path} names (the {@code site-packages} of an environment with pytest, which the
 * build installs pytest into for the Python CI, or {@code -Ppytest-path=...}), and with stand-ins for pytest. The
 * processor side is covered with a stand-in by {@code PytestAssertionRewritingTest} of inject-python-test.
 */
class PytestAssertionRewritingTest {

    private static final String SOURCE = """
        def test_sum():
            values = [1, 2, 3]
            assert sum(values) + 1 == len(values) * 2
        """;

    @TempDir
    Path directory;

    @Test
    void testModulesGetPytestExplanations() throws Exception {
        String pytestPath = System.getProperty("micronaut.test.pytest.path");
        assumeTrue(pytestPath != null && !pytestPath.isBlank(), "no pytest to rewrite with");
        PythonAstParser parser = new PythonAstParser();
        try {
            parser.pytestRoots(PytestAssertionRewriting.roots(pytestPath));
            Path testModule = directory.resolve("test_sample.py");
            Files.writeString(testModule, SOURCE);
            Path plainModule = directory.resolve("sample.py");
            Files.writeString(plainModule, SOURCE);

            List<PythonAstParser.TransformResult> results = parser.transform(
                visitorContext(),
                Source.newBuilder(PythonAstParser.PYTHON, testModule.toFile()).build(),
                Source.newBuilder(PythonAstParser.PYTHON, plainModule.toFile()).build()
            );

            assertTrue(parser.requiresRuntimeBytecode(results.get(0)));
            assertFalse(parser.requiresRuntimeBytecode(results.get(1)));
            String failure = failure(parser, results.get(0), "test_sum");
            // the comparison details (a dict diff, say) come from the hook pytest installs while it runs a test
            assertTrue(failure.contains("assert (6 + 1) == (3 * 2)"), failure);
            assertTrue(failure.contains("where 6 = sum([1, 2, 3])"), failure);
            assertEquals("", failure(parser, results.get(1), "test_sum"));
        } finally {
            parser.close();
        }
    }

    @Test
    void aFailingRewriteLeavesThePlainAssertsWithAWarning() throws Exception {
        // a rewriter that edits the tree, then fails: the bytecode is compiled from the tree as it was
        Path pytest = fakePytest("""
            import ast

            def rewrite_asserts(mod, source, module_path=None, config=None):
                mod.body = [ast.Pass()]
                raise TypeError('an unexpected signature')
            """);
        PythonAstParser parser = new PythonAstParser();
        try {
            parser.pytestRoots(List.of(pytest));
            Path testModule = directory.resolve("test_sample.py");
            Files.writeString(testModule, SOURCE);

            PythonAstParser.TransformResult result = parser.transform(
                visitorContext(), Source.newBuilder(PythonAstParser.PYTHON, testModule.toFile()).build()).get(0);

            assertFalse(parser.requiresRuntimeBytecode(result));
            List<PythonDiagnostic> warnings = result.validationErrors().stream()
                .filter(diagnostic -> diagnostic.rule().equals("pytest-assertion-rewrite"))
                .toList();
            assertEquals(1, warnings.size(), result.validationErrors().toString());
            assertEquals(PythonDiagnostic.Kind.WARNING, warnings.get(0).kind());
            assertTrue(warnings.get(0).message().contains("TypeError: an unexpected signature"), warnings.get(0).message());
            assertEquals("", failure(parser, result, "test_sum"));
        } finally {
            parser.close();
        }
    }

    @Test
    void noLaterImportIsServedFromThePytestDirectories() throws Exception {
        Path pytest = fakePytest("""
            def rewrite_asserts(mod, source, module_path=None, config=None):
                pass
            """);
        Files.writeString(pytest.resolve("only_in_the_pytest_directories.py"), "VALUE = 1\n");
        PythonAstParser parser = new PythonAstParser();
        try {
            parser.pytestRoots(List.of(pytest));
            Path testModule = directory.resolve("test_sample.py");
            Files.writeString(testModule, SOURCE);

            parser.transform(visitorContext(), Source.newBuilder(PythonAstParser.PYTHON, testModule.toFile()).build());

            Value imported = parser.context().eval(PythonAstParser.PYTHON, """
                def _imported():
                    import sys
                    finders = [type(finder).__name__ for finder in sys.meta_path if type(finder).__name__ == '_MnPytestFinder']
                    pytest_modules = sorted(name for name in sys.modules if name.split('.')[0] == '_pytest')
                    try:
                        import only_in_the_pytest_directories
                        return 'imported'
                    except ImportError:
                        return 'not imported, finders: ' + str(finders) + ', pytest modules: ' + str(pytest_modules)
                _imported
                """);
            assertEquals("not imported, finders: [], pytest modules: []", imported.execute().asString());
        } finally {
            parser.close();
        }
    }

    @Test
    void anotherPytestDirectoryImportsItsOwnPytest() throws Exception {
        Path pytest = fakePytest("""
            import ast

            def rewrite_asserts(mod, source, module_path=None, config=None):
                mod.body.insert(0, ast.parse("REWRITTEN = True").body[0])
            """);
        Path empty = Files.createDirectories(directory.resolve("empty-site-packages"));
        PythonAstParser parser = new PythonAstParser();
        try {
            Path testModule = directory.resolve("test_sample.py");
            Files.writeString(testModule, SOURCE);

            // the same parser, as a processing session reuses it, with pytest and then with a directory without it
            // (a transformation forgets the results of the one before it)
            parser.pytestRoots(List.of(pytest));
            PythonAstParser.TransformResult rewritten = parser.transform(
                visitorContext(), Source.newBuilder(PythonAstParser.PYTHON, testModule.toFile()).build()).get(0);
            assertTrue(parser.requiresRuntimeBytecode(rewritten), rewritten.validationErrors().toString());

            parser.pytestRoots(List.of(empty));
            PythonAstParser.TransformResult plain = parser.transform(
                visitorContext(), Source.newBuilder(PythonAstParser.PYTHON, testModule.toFile()).build()).get(0);
            assertFalse(parser.requiresRuntimeBytecode(plain));
            assertEquals("", failure(parser, plain, "test_sum"));

            // pytest installed into the directory later: a new environment, which imports it
            fakePytest(empty, "def rewrite_asserts(mod, source, module_path=None, config=None):\n    pass\n");
            parser.pytestRoots(List.of(empty));
            PythonAstParser.TransformResult installed = parser.transform(
                visitorContext(), Source.newBuilder(PythonAstParser.PYTHON, testModule.toFile()).build()).get(0);
            assertTrue(parser.requiresRuntimeBytecode(installed));
        } finally {
            parser.close();
        }
    }

    @Test
    void aReusedParserRewritesAfterTheCompilationStateIsReset() throws Exception {
        Path pytest = fakePytest("""
            import ast

            def rewrite_asserts(mod, source, module_path=None, config=None):
                mod.body.insert(0, ast.parse("REWRITTEN = True").body[0])
            """);
        PythonAstParser parser = new PythonAstParser();
        try {
            Path testModule = directory.resolve("test_sample.py");
            Files.writeString(testModule, SOURCE);
            parser.pytestRoots(List.of(pytest));

            // two compilations of the test sources by one parser, as a processing session (a compiler daemon,
            // a dev reload) runs them: the session releases the state of the first before the second
            PythonAstParser.TransformResult first = parser.transform(
                visitorContext(), Source.newBuilder(PythonAstParser.PYTHON, testModule.toFile()).build()).get(0);
            assertTrue(parser.requiresRuntimeBytecode(first), first.validationErrors().toString());
            Value rewriter = parser.context().eval(PythonAstParser.PYTHON, "next(iter(_mn_pytest_rewriters.values()))");
            parser.resetCompilationState();

            PythonAstParser.TransformResult second = parser.transform(
                visitorContext(), Source.newBuilder(PythonAstParser.PYTHON, testModule.toFile()).build()).get(0);
            assertTrue(parser.requiresRuntimeBytecode(second), second.validationErrors().toString());
            // pytest was imported once: the rewriter of the first compilation served the second
            assertTrue(isTheOnlyRewriter(parser, rewriter));

            // pytest changed: the rewriter of the old environment is released
            fakePytest(pytest, "def rewrite_asserts(mod, source, module_path=None, config=None):\n    pass\n");
            parser.resetCompilationState();
            PythonAstParser.TransformResult third = parser.transform(
                visitorContext(), Source.newBuilder(PythonAstParser.PYTHON, testModule.toFile()).build()).get(0);
            assertTrue(parser.requiresRuntimeBytecode(third), third.validationErrors().toString());
            assertFalse(isTheOnlyRewriter(parser, rewriter));
            assertEquals(1L, parser.context().getBindings(PythonAstParser.PYTHON).getMember("_mn_pytest_rewriters").getHashSize());
        } finally {
            parser.close();
        }
    }

    @Test
    void theReaderReadsOnlyPythonSourcesWhoseRealPathIsUnderARoot() throws Exception {
        Path root = Files.createDirectories(directory.resolve("site-packages"));
        Path outside = Files.createDirectories(directory.resolve("outside"));
        Files.writeString(root.resolve("inside.py"), "INSIDE = 1\n");
        Files.writeString(root.resolve("notes.txt"), "text\n");
        Files.writeString(outside.resolve("secret.py"), "SECRET = 1\n");
        Files.createSymbolicLink(root.resolve("linked.py"), outside.resolve("secret.py"));
        Files.createSymbolicLink(root.resolve("linked"), outside);
        Files.createSymbolicLink(root.resolve("alias.py"), root.resolve("inside.py"));

        Function<String, String> reader = PytestAssertionRewriting.reader(List.of(root));

        assertEquals("INSIDE = 1\n", reader.apply(root.resolve("inside.py").toString()));
        assertEquals("INSIDE = 1\n", reader.apply(root.resolve("alias.py").toString()));
        assertNull(reader.apply(root.resolve("notes.txt").toString()));
        assertNull(reader.apply(root.resolve("missing.py").toString()));
        assertNull(reader.apply(root.resolve("linked.py").toString()));
        assertNull(reader.apply(root.resolve("linked/secret.py").toString()));
        assertNull(reader.apply(root.resolve("../outside/secret.py").toString()));
        assertNull(reader.apply(outside.resolve("secret.py").toString()));
    }

    @Test
    void theEnvironmentFollowsLinksUnderARootButReadsNothingOutsideIt() throws Exception {
        Path root = Files.createDirectories(directory.resolve("site-packages"));
        Path one = Files.createDirectories(root.resolve("versions/one"));
        Path two = Files.createDirectories(root.resolve("versions/two"));
        Files.writeString(one.resolve("__init__.py"), "VERSION = 1\n");
        Files.writeString(two.resolve("__init__.py"), "VERSION = 2\n");
        Path outside = Files.createDirectories(directory.resolve("outside"));
        Files.writeString(outside.resolve("secret.py"), "SECRET = 1\n");
        Files.createSymbolicLink(root.resolve("secret.py"), outside.resolve("secret.py"));
        Path linked = Files.createSymbolicLink(root.resolve("linked"), one);

        String environment = PytestAssertionRewriting.environment(List.of(root));
        Files.writeString(outside.resolve("secret.py"), "SECRET = 2\n");
        assertEquals(environment, PytestAssertionRewriting.environment(List.of(root)));

        Files.delete(linked);
        Files.createSymbolicLink(linked, two);
        assertNotEquals(environment, PytestAssertionRewriting.environment(List.of(root)));
    }

    private static boolean isTheOnlyRewriter(PythonAstParser parser, Value rewriter) {
        return parser.context().eval(PythonAstParser.PYTHON, """
            lambda rewriter: list(_mn_pytest_rewriters.values()) == [rewriter] and next(iter(_mn_pytest_rewriters.values())) is rewriter
            """).execute(rewriter).asBoolean();
    }

    /**
     * A directory holding a stand-in for pytest's assertion rewriting module.
     */
    private Path fakePytest(String rewrite) throws Exception {
        return fakePytest(directory.resolve("site-packages"), rewrite);
    }

    private static Path fakePytest(Path root, String rewrite) throws Exception {
        Path assertion = root.resolve("_pytest/assertion");
        Files.createDirectories(assertion);
        Files.writeString(root.resolve("_pytest/__init__.py"), "");
        Files.writeString(assertion.resolve("__init__.py"), "");
        Files.writeString(assertion.resolve("rewrite.py"), rewrite);
        return root;
    }

    /**
     * Runs a test function of the runtime bytecode of a module, as the runtime loads it from its cache.
     */
    private static String failure(PythonAstParser parser, PythonAstParser.TransformResult result, String function) {
        String filename = result.originalSource().getPath();
        PythonBytecodeCompiler.Result bytecode = parser.compileRuntimeBytecode(result, filename);
        Value run = parser.context().eval(PythonAstParser.PYTHON, """
            def _run(data, function):
                import contextlib
                import marshal
                # the rewritten bytecode imports pytest, which the processor imports only in its environment
                rewriters = [rewriter for rewriter in globals().get('_mn_pytest_rewriters', {}).values() if rewriter is not None]
                with rewriters[-1].environment if rewriters else contextlib.nullcontext():
                    namespace = {'__name__': 'sample_module'}
                    exec(marshal.loads(bytes(b & 0xff for b in data)[16:]), namespace)
                    try:
                        namespace[function]()
                    except AssertionError as error:
                        return str(error)
                    return 'passed'
            _run
            """);
        return run.execute(bytecode.bytes(), function).asString();
    }

    private static VisitorContext visitorContext() {
        return (VisitorContext) Proxy.newProxyInstance(
            VisitorContext.class.getClassLoader(),
            new Class<?>[] { VisitorContext.class },
            (proxy, method, args) -> {
                if ("getClassElements".equals(method.getName())) {
                    return ClassElement.ZERO_CLASS_ELEMENTS;
                }
                if (Optional.class.equals(method.getReturnType())) {
                    return Optional.empty();
                }
                if (method.getReturnType().equals(boolean.class)) {
                    return false;
                }
                if (method.getReturnType().equals(int.class)) {
                    return 0;
                }
                return null;
            }
        );
    }
}
