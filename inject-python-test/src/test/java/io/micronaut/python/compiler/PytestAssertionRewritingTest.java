package io.micronaut.python.compiler;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.python.ValueCoercible;
import io.micronaut.python.processing.PythonAnnotationProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pytest's assertion rewriting, applied by the processor to the runtime bytecode of the test modules when
 * {@link PythonAnnotationProcessor#PYTEST_PATH_OPTION} names where pytest is installed. A stand-in for pytest,
 * whose {@code rewrite_asserts} names the failing expression, keeps the test independent of an installed pytest.
 */
class PytestAssertionRewritingTest {

    private static final String CHECKS = """
        from jakarta.inject import Singleton
        from java.lang import RuntimeException


        class Oops(RuntimeException):
            pass


        @Singleton
        class %s:
            def check(self) -> str:
                values = [1, 2, 3]
                try:
                    assert sum(values) + 1 == len(values) * 2
                except AssertionError as error:
                    return 'AssertionError: ' + str(error)
                return 'passed'

            def oops(self) -> str:
                try:
                    raise Oops()
                except Exception as error:
                    return type(error).__name__
        """;

    private static final String DEPENDENCY = "PREFIX = 'rewritten: '\n";

    @TempDir
    Path temporaryDirectory;

    @Test
    void theAssertsOfTestModulesAreRewrittenInTheirRuntimeBytecode() throws Exception {
        Path pytest = fakePytest();
        Path sources = Files.createDirectories(temporaryDirectory.resolve("src/test/python/example"));
        Files.writeString(sources.resolve("__init__.py"), "");
        Files.writeString(sources.resolve("test_power.py"), CHECKS.formatted("PowerCheck"));
        Files.writeString(sources.resolve("power_checks.py"), CHECKS.formatted("PlainCheck"));
        File output = Files.createDirectories(temporaryDirectory.resolve("classes/test")).toFile();

        PyronautCompiler.builder()
            .pythonSrc(sources.getParent().toString())
            .targetDir(output)
            .options(List.of("-A" + PythonAnnotationProcessor.PYTEST_PATH_OPTION + "=" + pytest))
            .build()
            .compile();

        // the test module gets runtime bytecode for the rewritten asserts, the other module needs none
        try (var files = Files.walk(output.toPath())) {
            List<String> caches = files.map(file -> file.getFileName().toString()).filter(name -> name.endsWith(".pyc")).toList();
            assertTrue(caches.stream().anyMatch(name -> name.startsWith("test_power.")), "bytecode caches: " + caches);
        }
        try (URLClassLoader classLoader = new URLClassLoader(new URL[]{output.toURI().toURL()});
             ApplicationContext context = ApplicationContext.builder().classLoader(classLoader).build().start()) {
            var power = ((ValueCoercible) context.getBean(classLoader.loadClass("example.PowerCheck"))).asPolyglotValue();
            var plain = ((ValueCoercible) context.getBean(classLoader.loadClass("example.PlainCheck"))).asPolyglotValue();

            assertEquals("AssertionError: rewritten: sum(values) + 1 == len(values) * 2", power.invokeMember("check").asString());
            // the runtime transformations of the module still apply: the Java base of the exception is stripped
            assertEquals("Oops", power.invokeMember("oops").asString());
            // a module pytest does not collect keeps its plain asserts
            assertEquals("AssertionError: ", plain.invokeMember("check").asString());
            assertEquals("Oops", plain.invokeMember("oops").asString());
        }
    }

    @Test
    void withoutTheOptionTestModulesKeepTheirPlainAsserts() throws Exception {
        Path sources = Files.createDirectories(temporaryDirectory.resolve("src/test/python/example"));
        Files.writeString(sources.resolve("__init__.py"), "");
        Files.writeString(sources.resolve("test_power.py"), CHECKS.formatted("PowerCheck"));
        File output = Files.createDirectories(temporaryDirectory.resolve("classes/test")).toFile();

        PyronautCompiler.builder()
            .pythonSrc(sources.getParent().toString())
            .targetDir(output)
            .build()
            .compile();

        try (URLClassLoader classLoader = new URLClassLoader(new URL[]{output.toURI().toURL()});
             ApplicationContext context = ApplicationContext.builder().classLoader(classLoader).build().start()) {
            var power = ((ValueCoercible) context.getBean(classLoader.loadClass("example.PowerCheck"))).asPolyglotValue();
            assertEquals("AssertionError: ", power.invokeMember("check").asString());
            assertEquals("Oops", power.invokeMember("oops").asString());
        }
    }

    @Test
    void anUnimportablePytestLeavesTheAssertsAlone() throws Exception {
        Path sources = Files.createDirectories(temporaryDirectory.resolve("src/test/python/example"));
        Files.writeString(sources.resolve("__init__.py"), "");
        Files.writeString(sources.resolve("test_power.py"), CHECKS.formatted("PowerCheck"));
        File output = Files.createDirectories(temporaryDirectory.resolve("classes/test")).toFile();

        PyronautCompiler.builder()
            .pythonSrc(sources.getParent().toString())
            .targetDir(output)
            .options(List.of("-A" + PythonAnnotationProcessor.PYTEST_PATH_OPTION + "=" + Files.createDirectories(temporaryDirectory.resolve("empty"))))
            .build()
            .compile();

        try (URLClassLoader classLoader = new URLClassLoader(new URL[]{output.toURI().toURL()});
             ApplicationContext context = ApplicationContext.builder().classLoader(classLoader).build().start()) {
            var power = ((ValueCoercible) context.getBean(classLoader.loadClass("example.PowerCheck"))).asPolyglotValue();
            assertEquals("AssertionError: ", power.invokeMember("check").asString());
        }
    }

    @Test
    void installingPytestIntoTheDirectoryRebuildsTheTestModules() throws Exception {
        Path sources = Files.createDirectories(temporaryDirectory.resolve("src/test/python/example"));
        Files.writeString(sources.resolve("__init__.py"), "");
        Files.writeString(sources.resolve("test_power.py"), CHECKS.formatted("PowerCheck"));
        File output = Files.createDirectories(temporaryDirectory.resolve("classes/test")).toFile();
        Path sitePackages = Files.createDirectories(temporaryDirectory.resolve("site-packages"));

        compileIncrementally(sources.getParent(), output, sitePackages);
        assertEquals("AssertionError: ", check(output));

        // the same option and sources, with pytest installed into the directory since
        assertEquals(sitePackages, fakePytest());
        compileIncrementally(sources.getParent(), output, sitePackages);
        assertEquals("AssertionError: rewritten: sum(values) + 1 == len(values) * 2", check(output));
    }

    @Test
    void installingOrChangingAPytestDependencyRebuildsTheTestModules() throws Exception {
        Path sources = Files.createDirectories(temporaryDirectory.resolve("src/test/python/example"));
        Files.writeString(sources.resolve("__init__.py"), "");
        Files.writeString(sources.resolve("test_power.py"), CHECKS.formatted("PowerCheck"));
        File output = Files.createDirectories(temporaryDirectory.resolve("classes/test")).toFile();
        Path sitePackages = fakePytest();
        Files.delete(sitePackages.resolve("fake_pytest_dependency.py"));

        // pytest does not import without its dependency
        compileIncrementally(sources.getParent(), output, sitePackages);
        assertEquals("AssertionError: ", check(output));

        // the same option, sources and pytest, with its dependency installed into the directory since
        Files.writeString(sitePackages.resolve("fake_pytest_dependency.py"), DEPENDENCY);
        compileIncrementally(sources.getParent(), output, sitePackages);
        assertEquals("AssertionError: rewritten: sum(values) + 1 == len(values) * 2", check(output));

        // the dependency changed in place, as an upgrade that keeps its file names changes it
        Files.writeString(sitePackages.resolve("fake_pytest_dependency.py"), "PREFIX = 'upgraded and rewritten: '\n");
        compileIncrementally(sources.getParent(), output, sitePackages);
        assertEquals("AssertionError: upgraded and rewritten: sum(values) + 1 == len(values) * 2", check(output));

        // the same length, and the same modification time
        Path dependency = sitePackages.resolve("fake_pytest_dependency.py");
        FileTime modified = Files.getLastModifiedTime(dependency);
        Files.writeString(dependency, "PREFIX = 'UPGRADED AND REWRITTEN: '\n");
        Files.setLastModifiedTime(dependency, modified);
        compileIncrementally(sources.getParent(), output, sitePackages);
        assertEquals("AssertionError: UPGRADED AND REWRITTEN: sum(values) + 1 == len(values) * 2", check(output));
    }

    @Test
    void installingPytestThroughALinkedDirectoryRebuildsTheTestModules() throws Exception {
        Path sources = Files.createDirectories(temporaryDirectory.resolve("src/test/python/example"));
        Files.writeString(sources.resolve("__init__.py"), "");
        Files.writeString(sources.resolve("test_power.py"), CHECKS.formatted("PowerCheck"));
        File output = Files.createDirectories(temporaryDirectory.resolve("classes/test")).toFile();
        Path sitePackages = Files.createDirectories(temporaryDirectory.resolve("site-packages"));
        Path linked = Files.createSymbolicLink(temporaryDirectory.resolve("linked-site-packages"), sitePackages);

        compileIncrementally(sources.getParent(), output, linked);
        assertEquals("AssertionError: ", check(output));

        // pytest installed into the directory the option names through a link since
        assertEquals(sitePackages, fakePytest());
        compileIncrementally(sources.getParent(), output, linked);
        assertEquals("AssertionError: rewritten: sum(values) + 1 == len(values) * 2", check(output));
    }

    @Test
    void retargetingALinkedPytestDependencyRebuildsTheTestModules() throws Exception {
        Path sources = Files.createDirectories(temporaryDirectory.resolve("src/test/python/example"));
        Files.writeString(sources.resolve("__init__.py"), "");
        Files.writeString(sources.resolve("test_power.py"), CHECKS.formatted("PowerCheck"));
        File output = Files.createDirectories(temporaryDirectory.resolve("classes/test")).toFile();
        Path sitePackages = fakePytest();
        Files.delete(sitePackages.resolve("fake_pytest_dependency.py"));
        Path one = Files.createDirectories(sitePackages.resolve("versions/one"));
        Path two = Files.createDirectories(sitePackages.resolve("versions/two"));
        Files.writeString(one.resolve("__init__.py"), "PREFIX = 'one: '\n");
        Files.writeString(two.resolve("__init__.py"), "PREFIX = 'two: '\n");
        Path dependency = Files.createSymbolicLink(sitePackages.resolve("fake_pytest_dependency"), one);

        compileIncrementally(sources.getParent(), output, sitePackages);
        assertEquals("AssertionError: one: sum(values) + 1 == len(values) * 2", check(output));

        // the same sources under the directory, the package linked to the other version since
        Files.delete(dependency);
        Files.createSymbolicLink(dependency, two);
        compileIncrementally(sources.getParent(), output, sitePackages);
        assertEquals("AssertionError: two: sum(values) + 1 == len(values) * 2", check(output));

        // linked to versions in another of the directories, unchanged between the builds
        Path other = Files.createDirectories(temporaryDirectory.resolve("other-site-packages"));
        Path three = Files.createDirectories(other.resolve("versions/three"));
        Path four = Files.createDirectories(other.resolve("versions/four"));
        Files.writeString(three.resolve("__init__.py"), "PREFIX = 'three: '\n");
        Files.writeString(four.resolve("__init__.py"), "PREFIX = 'four: '\n");
        Files.delete(dependency);
        Files.createSymbolicLink(dependency, three);
        compileIncrementally(sources.getParent(), output, sitePackages, other);
        assertEquals("AssertionError: three: sum(values) + 1 == len(values) * 2", check(output));

        Files.delete(dependency);
        Files.createSymbolicLink(dependency, four);
        compileIncrementally(sources.getParent(), output, sitePackages, other);
        assertEquals("AssertionError: four: sum(values) + 1 == len(values) * 2", check(output));
    }

    private void compileIncrementally(Path sources, File output, Path... pytest) {
        PyronautCompiler.builder()
            .pythonSrc(sources.toString())
            .targetDir(output)
            .incremental(true)
            .incrementalCacheDirectory(temporaryDirectory.resolve("cache").toFile())
            .options(List.of("-A" + PythonAnnotationProcessor.PYTEST_PATH_OPTION + "="
                + Arrays.stream(pytest).map(Path::toString).collect(Collectors.joining(File.pathSeparator))))
            .build()
            .compile();
    }

    private static String check(File output) throws Exception {
        try (URLClassLoader classLoader = new URLClassLoader(new URL[]{output.toURI().toURL()});
             ApplicationContext context = ApplicationContext.builder().classLoader(classLoader).build().start()) {
            var power = ((ValueCoercible) context.getBean(classLoader.loadClass("example.PowerCheck"))).asPolyglotValue();
            return power.invokeMember("check").asString();
        }
    }

    /**
     * A stand-in for pytest's {@code _pytest.assertion.rewrite}, importing a top-level module of its own, as pytest
     * imports pluggy.
     */
    private Path fakePytest() throws Exception {
        Path root = Files.createDirectories(temporaryDirectory.resolve("site-packages"));
        Path assertion = Files.createDirectories(root.resolve("_pytest/assertion"));
        Files.writeString(root.resolve("_pytest/__init__.py"), "");
        Files.writeString(assertion.resolve("__init__.py"), "");
        Files.writeString(root.resolve("fake_pytest_dependency.py"), DEPENDENCY);
        Files.writeString(assertion.resolve("rewrite.py"), """
            import ast
            from fake_pytest_dependency import PREFIX


            def rewrite_asserts(mod, source, module_path=None, config=None):
                text = source.decode('utf-8')

                class Rewriter(ast.NodeTransformer):
                    def visit_Assert(self, node):
                        message = ast.Constant(PREFIX + ast.get_source_segment(text, node.test))
                        failure = ast.Raise(ast.Call(ast.Name('AssertionError', ast.Load()), [message], []), None)
                        return ast.copy_location(ast.If(ast.UnaryOp(ast.Not(), node.test), [failure], []), node)

                Rewriter().visit(mod)
                ast.fix_missing_locations(mod)
            """);
        assertFalse(Files.exists(root.resolve("pytest")));
        return root;
    }
}
