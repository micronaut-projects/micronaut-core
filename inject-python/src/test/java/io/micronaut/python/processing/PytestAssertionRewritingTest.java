package io.micronaut.python.processing;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.python.compiler.PythonBytecodeCompiler;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Pytest's assertion rewriting of the runtime tree of test modules, with the pytest the system property
 * {@code micronaut.test.pytest.path} names (the {@code site-packages} of an environment with pytest; the
 * build passes {@code -Ppytest-path=...} on). Without it the test is skipped: the processor side is covered
 * with a stand-in for pytest by {@code PytestAssertionRewritingTest} of inject-python-test.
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

    /**
     * Runs a test function of the runtime bytecode of a module, as the runtime loads it from its cache.
     */
    private static String failure(PythonAstParser parser, PythonAstParser.TransformResult result, String function) {
        String filename = result.originalSource().getPath();
        PythonBytecodeCompiler.Result bytecode = parser.compileRuntimeBytecode(result, filename);
        Value run = parser.context().eval(PythonAstParser.PYTHON, """
            def _run(data, function):
                import marshal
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
