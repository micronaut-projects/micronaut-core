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
package io.micronaut.python.compiler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import io.micronaut.python.processing.PythonAnnotationProcessor;
import io.micronaut.python.processing.PythonAstParser;
import io.micronaut.python.processing.PythonProcessingSession;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import java.io.IOException;
import java.io.File;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PyronautCompilerIncrementalTest {
    private static final FileTime UNCHANGED_MARKER = FileTime.fromMillis(1_000);

    @Test
    void incrementalCompilationIsDisabledByDefault(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = Files.createDirectories(directory.resolve("classes"));
        Path cache = directory.resolve("incremental");
        Files.writeString(sources.resolve("Greeting.java"), "public class Greeting {}\n");

        PyronautCompiler.builder()
            .javaSrc(sources.toString())
            .targetDir(output.toFile())
            .incrementalCacheDirectory(cache.toFile())
            .build()
            .compile();

        assertFalse(Files.exists(cache));
    }

    @Test
    void restoresSystemPropertiesChangedByAnnotationProcessors(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = Files.createDirectories(directory.resolve("classes"));
        Files.writeString(sources.resolve("Greeting.java"), "public class Greeting {}\n");
        String property = "micronaut.test.compiler.processor.option";
        String previous = System.getProperty(property);
        Properties systemProperties = System.getProperties();
        System.setProperty(property, "before");
        try {
            PyronautCompiler.builder()
                .javaSrc(sources.toString())
                .targetDir(output.toFile())
                .annotationProcessors(List.of(new SystemPropertyMutatingProcessor(property)))
                .build()
                .compile();

            assertEquals("before", System.getProperty(property));
            assertSame(systemProperties, System.getProperties());
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    @Test
    void packageWildcardOnlySelectsSourcesImportingThatAnnotationPackage(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path pythonController = Files.writeString(python.resolve("controller.py"), """
            from micronaut.http.annotation import Get
            @Get("/")
            def index():
                return "ok"
            """);
        Path unrelatedPython = Files.writeString(python.resolve("seed.py"), "value = 1\n");
        Path javaController = Files.writeString(java.resolve("Controller.java"), """
            import io.micronaut.http.annotation.Get;
            class Controller {
                @Get("/") String index() { return "ok"; }
            }
            """);
        Path unrelatedJava = Files.writeString(java.resolve("Seed.java"), "class Seed {}\n");

        Set<String> matches = PyronautJavaCompiler.sourcesUsingAnnotations(
            Set.of("io.micronaut.http.annotation.*"),
            java.toString(),
            python.toString()
        );

        assertEquals(Set.of(
            pythonController.toRealPath().toString(),
            javaController.toRealPath().toString()
        ), matches);
        assertFalse(matches.contains(unrelatedPython.toRealPath().toString()));
        assertFalse(matches.contains(unrelatedJava.toRealPath().toString()));
    }

    @Test
    void reusesPythonProcessingSessionAcrossIncrementalCompilations(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = Files.createDirectories(directory.resolve("classes"));
        Path cache = directory.resolve("incremental");
        Path source = python.resolve("example.py");
        Files.writeString(source, "class Example:\n    value: int = 1\n");

        try (PythonProcessingSession session = new PythonProcessingSession()) {
            compilePython(python, java, output, cache, session);
            assertTrue(session.initialized());

            Files.writeString(source, "class Example:\n    value: int = 2\n");
            compilePython(python, java, output, cache, session);
            assertTrue(Files.readString(output.resolve(
                "META-INF/GRAALPY-VFS/micronaut-application/src/example.py"
            )).contains("value: int = 2"));
        }
    }

    @Test
    void keepsTheWarmContextAcrossCompilationsOfAnUnchangedClasspath(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = Files.createDirectories(directory.resolve("classes"));
        Path classes = Files.createDirectories(directory.resolve("sibling-classes"));
        Files.writeString(classes.resolve("Marker.txt"), "unchanged");
        Path jar = directory.resolve("library.jar");
        writeJar(jar, "unchanged");
        Path source = Files.writeString(python.resolve("example.py"), "class Example:\n    value: int = 1\n");

        try (PythonProcessingSession session = new PythonProcessingSession()) {
            compilePython(python, java, output, List.of(classes.toFile(), jar.toFile()), session);
            PythonAstParser first = session.parser(getClass().getClassLoader(), false);

            // a compiler daemon compiles the same project again: the sources changed, the class path did not,
            // and the GraalPy context, the costly half of a cold compilation, is kept
            Files.writeString(source, "class Example:\n    value: int = 2\n");
            compilePython(python, java, output, List.of(classes.toFile(), jar.toFile()), session);
            assertSame(first, session.parser(getClass().getClassLoader(), false));
            assertTrue(Files.readString(output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src/example.py")).contains("value: int = 2"));
        }
    }

    private static void writeJar(Path jar, String content) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new ZipEntry("marker.txt"));
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    private static void compilePython(Path python, Path java, Path output, List<File> classpath, PythonProcessingSession session) {
        PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .javaSrc(java.toString())
            .targetDir(output.toFile())
            .classpath(classpath)
            .pythonProcessingSession(session)
            .build()
            .compile();
    }

    @Test
    void reusablePythonSessionPreservesAnnotationMetadata(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = Files.createDirectories(directory.resolve("classes"));
        Path httpClasspath = Path.of(io.micronaut.http.annotation.Controller.class
            .getProtectionDomain().getCodeSource().getLocation().toURI());
        Path source = python.resolve("controller.py");
        Files.writeString(source, """
            from micronaut.http.annotation import Controller, Get
            @Controller("/")
            class Example:
                @Get("/")
                def index(self) -> str:
                    return "first"
            """);

        try (PythonProcessingSession session = new PythonProcessingSession()) {
            assertPythonControllerAnnotations(python, java, output, httpClasspath, session);
            Files.writeString(source, Files.readString(source).replace("first", "second"));
            assertPythonControllerAnnotations(python, java, output, httpClasspath, session);
        }
    }

    @Test
    void reusablePythonSessionRetainsTheProcessorClassLoader(@TempDir Path directory) throws Exception {
        Path processorPath = Files.writeString(directory.resolve("processors.jar"), "test");
        try (PythonProcessingSession session = new PythonProcessingSession()) {
            ClassLoader first = session.classLoader(
                List.of(processorPath.toFile()),
                () -> new java.net.URLClassLoader(new java.net.URL[0], getClass().getClassLoader())
            );
            ClassLoader second = session.classLoader(
                List.of(processorPath.toFile()),
                () -> new java.net.URLClassLoader(new java.net.URL[0], getClass().getClassLoader())
            );

            assertSame(first, second);

            Files.writeString(processorPath, "changed");
            ClassLoader changed = session.classLoader(
                List.of(processorPath.toFile()),
                () -> new java.net.URLClassLoader(new java.net.URL[0], getClass().getClassLoader())
            );
            assertNotSame(first, changed);
        }
    }

    @Test
    void reusablePythonSessionInvalidatesTheProcessorClassLoaderForExplodedClasses(
        @TempDir Path directory) throws Exception {
        Path processorPath = Files.createDirectories(directory.resolve("processor-classes"));
        Path processorClass = Files.writeString(processorPath.resolve("Example.class"), "first");
        FileTime directoryTime = Files.getLastModifiedTime(processorPath);
        try (PythonProcessingSession session = new PythonProcessingSession()) {
            ClassLoader first = session.classLoader(
                List.of(processorPath.toFile()),
                () -> new java.net.URLClassLoader(new java.net.URL[0], getClass().getClassLoader())
            );

            Files.writeString(processorClass, "changed");
            Files.setLastModifiedTime(processorPath, directoryTime);
            ClassLoader changed = session.classLoader(
                List.of(processorPath.toFile()),
                () -> new java.net.URLClassLoader(new java.net.URL[0], getClass().getClassLoader())
            );

            assertNotSame(first, changed);
        }
    }

    @Test
    void reportsSourcesSelectedForIncrementalCompilation(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = Files.writeString(
            sources.resolve("Alpha.java"),
            "public class Alpha { int value() { return 1; } }\n"
        );
        Path beta = Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");
        List<PyronautCompiler.IncrementalCompilationPlan> plans = new ArrayList<>();

        compileJavaWithPlanCallback(sources, output, cache, plans);
        assertEquals(1, plans.size());
        assertTrue(plans.getFirst().fullRebuild());
        assertEquals(Set.of(alpha.toRealPath(), beta.toRealPath()), Set.copyOf(plans.getFirst().sources()));

        plans.clear();
        Files.writeString(alpha, "public class Alpha { int value() { return 2; } }\n");
        compileJavaWithPlanCallback(sources, output, cache, plans);
        assertEquals(1, plans.size());
        assertFalse(plans.getFirst().fullRebuild());
        assertFalse(plans.getFirst().upToDate());
        assertEquals(List.of(alpha.toRealPath()), plans.getFirst().sources());

        plans.clear();
        compileJavaWithPlanCallback(sources, output, cache, plans);
        assertEquals(1, plans.size());
        assertTrue(plans.getFirst().upToDate());
        assertTrue(plans.getFirst().sources().isEmpty());
    }

    @Test
    void recompilesOnlyChangedIndependentJavaSources(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = sources.resolve("Alpha.java");
        Files.writeString(alpha, "public class Alpha { int value() { return 1; } }\n");
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");

        compileJava(sources, output, cache);
        Path betaClass = output.resolve("Beta.class");
        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);

        Files.writeString(alpha, "public class Alpha { int value() { return 2; } }\n");
        compileJava(sources, output, cache);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));
        assertTrue(Files.isRegularFile(cache.resolve("state.properties")));
    }

    @Test
    void noChangeCompilationLeavesOutputsUntouched(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Files.writeString(sources.resolve("Alpha.java"), "public class Alpha {}\n");

        compileJava(sources, output, cache);
        Path alphaClass = output.resolve("Alpha.class");
        Files.setLastModifiedTime(alphaClass, UNCHANGED_MARKER);

        compileJava(sources, output, cache);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(alphaClass));
    }

    @Test
    void tracksJavaIsolatingVisitorOutputsAcrossAddDeleteAndRename(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path one = sources.resolve("One.java");
        Path two = sources.resolve("Two.java");
        Files.writeString(one, """
            import io.micronaut.python.compiler.TestIsolate;
            @TestIsolate
            public class One {}
            """);
        Files.writeString(two, """
            import io.micronaut.python.compiler.TestIsolate;
            @TestIsolate
            public class Two {}
            """);

        compileJava(sources, output, cache);
        Path oneOutput = output.resolve("META-INF/pyronaut/isolating-One.txt");
        Path twoOutput = output.resolve("META-INF/pyronaut/isolating-Two.txt");
        Files.setLastModifiedTime(twoOutput, UNCHANGED_MARKER);

        Files.writeString(one, """
            import io.micronaut.python.compiler.TestIsolate;
            @TestIsolate
            public class One { int changed; }
            """);
        compileJava(sources, output, cache);
        assertTrue(Files.isRegularFile(oneOutput));
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(twoOutput));

        Files.delete(one);
        Path renamed = sources.resolve("Renamed.java");
        Files.writeString(renamed, """
            import io.micronaut.python.compiler.TestIsolate;
            @TestIsolate
            public class Renamed {}
            """);
        compileJava(sources, output, cache);

        assertFalse(Files.exists(oneOutput));
        assertFalse(Files.exists(output.resolve("One.class")));
        assertTrue(Files.isRegularFile(output.resolve("META-INF/pyronaut/isolating-Renamed.txt")));
        assertTrue(Files.isRegularFile(output.resolve("Renamed.class")));
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(twoOutput));
    }

    @Test
    void tracksClassesGeneratedFromIsolatingProcessorSources(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = sources.resolve("Alpha.java");
        Files.writeString(alpha, """
            import io.micronaut.python.compiler.TestIsolate;
            @TestIsolate
            public class Alpha {}
            """);
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");

        compileWithProcessor(
            sources,
            output,
            cache,
            new TestIsolatingSourceGeneratingProcessor()
        );
        Path generatedClass = output.resolve("generated/UnrelatedGenerated.class");
        Path betaClass = output.resolve("Beta.class");
        assertTrue(Files.isRegularFile(generatedClass));
        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);

        Files.writeString(alpha, """
            import io.micronaut.python.compiler.TestIsolate;
            @TestIsolate
            public class Alpha { int changed; }
            """);
        compileWithProcessor(
            sources,
            output,
            cache,
            new TestIsolatingSourceGeneratingProcessor()
        );

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));
        assertTrue(Files.isRegularFile(generatedClass));
        assertEquals(
            "true",
            state(cache).getProperty("processor.compatible"),
            Files.readString(cache.resolve("state.properties"))
        );

        Files.delete(alpha);
        compileWithProcessor(
            sources,
            output,
            cache,
            new TestIsolatingSourceGeneratingProcessor()
        );
        assertFalse(Files.exists(generatedClass));
    }

    @Test
    void recompilesTransitiveJavaDependents(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = sources.resolve("Alpha.java");
        Files.writeString(alpha, "public class Alpha { int value() { return 1; } }\n");
        Files.writeString(
            sources.resolve("Beta.java"),
            "public class Beta { Alpha alpha = new Alpha(); }\n"
        );

        compileJava(sources, output, cache);
        Path betaClass = output.resolve("Beta.class");
        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);

        Files.writeString(alpha, "public class Alpha { int value() { return 2; } }\n");
        compileJava(sources, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));
    }

    @Test
    @Timeout(value = 1, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void tracksJavaSourcesDeclaringAnonymousAndLocalClasses(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = Files.writeString(sources.resolve("Alpha.java"), """
            public class Alpha {
                static final Object ANONYMOUS = new Object() {};
                static class Member {}
                Object local() {
                    class Local {}
                    return new Local();
                }
            }
            """);
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");

        compileJava(sources, output, cache);

        assertEquals(
            Set.of("Alpha.class", "Alpha$1.class", "Alpha$1Local.class", "Alpha$Member.class"),
            sourceOutputs(cache, "Alpha.java")
        );
        assertEquals(Set.of("Beta.class"), sourceOutputs(cache, "Beta.java"));

        assertTrue(Files.deleteIfExists(alpha));
        compileJava(sources, output, cache);

        assertFalse(Files.exists(output.resolve("Alpha$1.class")));
        assertFalse(Files.exists(output.resolve("Alpha$1Local.class")));
        assertTrue(Files.isRegularFile(output.resolve("Beta.class")));
    }

    @Test
    void removesOutputsForDeletedJavaSources(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = sources.resolve("Alpha.java");
        Files.writeString(alpha, "public class Alpha {}\n");
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");

        compileJava(sources, output, cache);
        assertTrue(Files.deleteIfExists(alpha));
        compileJava(sources, output, cache);

        assertFalse(Files.exists(output.resolve("Alpha.class")));
        assertTrue(Files.isRegularFile(output.resolve("Beta.class")));
    }

    @Test
    void functionalInterfaceProviderKeepsPythonCompilationIncremental(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, """
            from java.util.function import Function
            from jakarta.inject import Singleton
            @Singleton
            class Alpha:
                def apply(self, fn: Function) -> int:
                    return 1
            """);
        Files.writeString(python.resolve("beta.py"), """
            from jakarta.inject import Singleton
            @Singleton
            class Beta:
                value: int = 2
            """);

        compilePython(python, java, output, cache);
        Set<String> providerOutputs = functionalInterfaceProviderOutputs(output);
        assertTrue(providerOutputs.stream().anyMatch(path -> path.endsWith("$Definition.class")));
        assertTrue(providerOutputs.stream().anyMatch(path -> path.startsWith(
            "META-INF/micronaut/io.micronaut.inject.BeanDefinitionReference/"
        )));
        Properties state = state(cache);
        assertEquals("true", state.getProperty("processor.compatible"));
        assertTrue(decodeStateList(state.getProperty("python.aggregating.outputs")).containsAll(providerOutputs));
        assertTrue(decodeStateList(state.getProperty("shared.outputs")).stream()
            .noneMatch(path -> path.contains("$PythonFunctionalInterfaces$")));

        Path betaBean = findOutput(output, "Beta$Definition.class");
        Files.setLastModifiedTime(betaBean, UNCHANGED_MARKER);
        Files.writeString(alpha, Files.readString(alpha).replace("return 1", "return 2"));
        compilePython(python, java, output, cache);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaBean));
        assertEquals(providerOutputs, functionalInterfaceProviderOutputs(output));
        assertEquals("true", state(cache).getProperty("processor.compatible"));
    }

    @Test
    void replacesTheFunctionalInterfaceProviderWhenItsInterfacesChange(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, """
            from java.util.function import Function
            from jakarta.inject import Singleton
            @Singleton
            class Alpha:
                def apply(self, fn: Function) -> int:
                    return 1
            """);

        compilePython(python, java, output, cache);
        Set<String> previousOutputs = functionalInterfaceProviderOutputs(output);
        assertFalse(previousOutputs.isEmpty());

        Files.writeString(alpha, """
            from java.util.function import Supplier
            from jakarta.inject import Singleton
            @Singleton
            class Alpha:
                def apply(self, fn: Supplier) -> int:
                    return 1
            """);
        compilePython(python, java, output, cache);

        Set<String> currentOutputs = functionalInterfaceProviderOutputs(output);
        assertFalse(currentOutputs.isEmpty());
        assertTrue(currentOutputs.stream().noneMatch(previousOutputs::contains));
        assertEquals(1, currentOutputs.stream().filter(path -> path.endsWith(".java")).count());
        Properties state = state(cache);
        assertEquals("true", state.getProperty("processor.compatible"));
        assertTrue(decodeStateList(state.getProperty("python.aggregating.outputs")).containsAll(currentOutputs));
    }

    @Test
    void preservesUnchangedPythonSourceOutputs(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, """
            from jakarta.inject import Singleton
            @Singleton
            class Alpha:
                value: int = 1
            """);
        Files.writeString(python.resolve("beta.py"), """
            from jakarta.inject import Singleton
            @Singleton
            class Beta:
                value: int = 2
            """);

        compilePython(python, java, output, cache);
        Path betaVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/beta.py"
        );
        Path alphaBean = findOutput(output, "Alpha$Definition.class");
        Path betaBean = findOutput(output, "Beta$Definition.class");
        Files.setLastModifiedTime(betaVfs, UNCHANGED_MARKER);
        Files.setLastModifiedTime(betaBean, UNCHANGED_MARKER);

        Files.writeString(alpha, """
            from jakarta.inject import Singleton
            @Singleton
            class Alpha:
                value: int = 3
            """);
        compilePython(python, java, output, cache);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaVfs));
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaBean));
        assertTrue(Files.readString(output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/alpha.py"
        )).contains("3"));

        Files.delete(alpha);
        compilePython(python, java, output, cache);
        assertFalse(Files.exists(alphaBean));
        assertTrue(Files.isRegularFile(betaBean));
    }

    @Test
    void aSourceRootNestedInAnotherOwnsItsModules(@TempDir Path directory) throws Exception {
        assertNestedRootOwnsItsModules(directory, false);
    }

    @Test
    void aSourceRootNestedInAnotherOwnsItsModulesWhenListedFirst(@TempDir Path directory) throws Exception {
        assertNestedRootOwnsItsModules(directory, true);
    }

    private static void assertNestedRootOwnsItsModules(Path directory, boolean innerFirst) throws Exception {
        Path outer = Files.createDirectories(directory.resolve("python"));
        Path inner = Files.createDirectories(outer.resolve("inner"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Files.writeString(outer.resolve("alpha.py"), """
            from jakarta.inject import Singleton
            @Singleton
            class Alpha:
                value: int = 1
            """);
        Path beta = inner.resolve("beta.py");
        Files.writeString(beta, """
            from jakarta.inject import Singleton
            @Singleton
            class Beta:
                value: int = 2
            """);
        String roots = innerFirst ? inner + "," + outer : outer + "," + inner;
        Path vfs = output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src");

        for (int value : new int[] {2, 3}) {
            Files.writeString(beta, Files.readString(beta).replaceAll("value: int = \\d", "value: int = " + value));
            PyronautCompiler.builder()
                .pythonSrc(roots)
                .javaSrc(java.toString())
                .targetDir(output.toFile())
                .incremental(true)
                .incrementalCacheDirectory(cache.toFile())
                .build()
                .compile();

            // a module of the inner root is its own, found and copied once
            assertTrue(Files.readString(vfs.resolve("beta.py")).contains("= " + value), "beta.py of the inner root");
            assertFalse(Files.exists(vfs.resolve("inner/beta.py")), "beta.py copied again under the outer root");
            assertTrue(Files.isRegularFile(vfs.resolve("alpha.py")));
            assertTrue(Files.isRegularFile(findOutput(output, "Beta$Definition.class")));
        }
    }

    @Test
    void preservesUnchangedPythonIsolatingVisitorAndBytecodeOutputs(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, """
            from io.micronaut.python.compiler import TestIsolate
            @TestIsolate
            class Alpha:
                value: int = 1
            """);
        Files.writeString(python.resolve("beta.py"), """
            from io.micronaut.python.compiler import TestIsolate
            @TestIsolate
            class Beta:
                value: int = 2
            """);

        compilePython(python, java, output, cache, true);
        Path betaVisitorOutput = output.resolve("META-INF/pyronaut/isolating-Beta.txt");
        Path alphaBytecode = findOutput(output, "alpha.", ".pyc");
        Path betaBytecode = findOutput(output, "beta.", ".pyc");
        Files.setLastModifiedTime(betaVisitorOutput, UNCHANGED_MARKER);
        Files.setLastModifiedTime(betaBytecode, UNCHANGED_MARKER);

        Files.writeString(alpha, """
            from io.micronaut.python.compiler import TestIsolate
            @TestIsolate
            class Alpha:
                value: int = 3
            """);
        compilePython(python, java, output, cache, true);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaVisitorOutput));
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaBytecode));

        Files.delete(alpha);
        compilePython(python, java, output, cache, true);
        assertFalse(Files.exists(alphaBytecode));
        assertTrue(Files.isRegularFile(betaBytecode));
    }

    @Test
    void tracksFilesOriginatingFromTypeAnnotatedTypesIncrementally(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        String alphaSource = """
            from enum import Enum
            from io.micronaut.python.compiler import TestTypeUseOrigin

            class Color(Enum):
                RED = "red"

            class Shape:
                sides: int = 3

            @TestTypeUseOrigin
            class Alpha:
                color: Color | None = None
                shape: Shape | None = None
                label: str | None = None

                def favourite(self) -> Color | None:
                    return self.color
            """;
        Files.writeString(alpha, alphaSource);
        Files.writeString(python.resolve("beta.py"), """
            from enum import Enum
            from io.micronaut.python.compiler import TestTypeUseOrigin

            class Size(Enum):
                SMALL = "small"

            @TestTypeUseOrigin
            class Beta:
                size: Size | None = None
            """);

        compilePython(python, java, output, cache);
        Path alphaColor = output.resolve("META-INF/pyronaut/type-use-Alpha-color.txt");
        Path alphaShape = output.resolve("META-INF/pyronaut/type-use-Alpha-shape.txt");
        Path alphaFavourite = output.resolve("META-INF/pyronaut/type-use-Alpha-favourite.txt");
        Path alphaLabel = output.resolve("META-INF/pyronaut/type-use-Alpha-label.txt");
        Path betaSize = output.resolve("META-INF/pyronaut/type-use-Beta-size.txt");
        assertEquals("TypeAnnotatedEnumElement", Files.readString(alphaColor));
        assertEquals("TypeAnnotatedClassElement", Files.readString(alphaShape));
        assertEquals("TypeAnnotatedEnumElement", Files.readString(alphaFavourite));
        assertEquals("TypeAnnotatedClassElement", Files.readString(alphaLabel));
        assertEquals("TypeAnnotatedEnumElement", Files.readString(betaSize));
        assertTrue(sourceOutputs(cache, "alpha.py").containsAll(Set.of(
            "META-INF/pyronaut/type-use-Alpha-color.txt",
            "META-INF/pyronaut/type-use-Alpha-shape.txt",
            "META-INF/pyronaut/type-use-Alpha-favourite.txt",
            "META-INF/pyronaut/type-use-Alpha-label.txt"
        )), Files.readString(cache.resolve("state.properties")));
        assertTrue(sourceOutputs(cache, "beta.py").contains("META-INF/pyronaut/type-use-Beta-size.txt"));
        Files.setLastModifiedTime(betaSize, UNCHANGED_MARKER);

        Files.writeString(alpha, alphaSource.replace("RED = \"red\"", "RED = \"crimson\""));
        compilePython(python, java, output, cache);
        assertTrue(Files.isRegularFile(alphaColor));
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaSize));

        Files.delete(alpha);
        compilePython(python, java, output, cache);
        assertFalse(Files.exists(alphaColor));
        assertFalse(Files.exists(alphaShape));
        assertFalse(Files.exists(alphaFavourite));
        assertFalse(Files.exists(alphaLabel));
        assertTrue(Files.isRegularFile(betaSize));
    }

    @Test
    void tracksMandatoryRuntimeBytecodeTransitionsIncrementally(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path application = python.resolve("application.py");
        String originalSource = "# original formatting\nanswer  =  42\n";
        Files.writeString(application, originalSource);
        Files.writeString(python.resolve("other.py"), "value = 1\n");

        compilePython(python, java, output, cache);
        Path vfsSource = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/application.py"
        );
        Path filesList = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/fileslist.txt"
        );
        assertEquals(originalSource, Files.readString(vfsSource));
        assertFalse(hasOutput(output, "application.", ".pyc"));
        assertTrue(Files.readString(filesList).contains("/src/application.py"));
        assertFalse(Files.readString(filesList).contains("/src/__pycache__/application."));

        String transformedSource = """
            import java
            Thread = java.type("java.lang.Thread")
            def yield_thread():
                Thread.yield_()
            """;
        Files.writeString(application, transformedSource);
        compilePython(python, java, output, cache);
        Path mandatoryBytecode = findOutput(output, "application.", ".pyc");
        assertEquals(transformedSource, Files.readString(vfsSource));
        assertTrue(Files.isRegularFile(mandatoryBytecode));
        assertTrue(Files.readString(filesList).contains("/src/__pycache__/application."));

        Files.setLastModifiedTime(vfsSource, UNCHANGED_MARKER);
        Files.setLastModifiedTime(mandatoryBytecode, UNCHANGED_MARKER);
        compilePython(python, java, output, cache);
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(vfsSource));
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(mandatoryBytecode));

        Files.writeString(application, originalSource);
        compilePython(python, java, output, cache);
        assertEquals(originalSource, Files.readString(vfsSource));
        assertFalse(hasOutput(output, "application.", ".pyc"));
        assertFalse(Files.readString(filesList).contains("/src/__pycache__/application."));

        Files.writeString(application, transformedSource);
        compilePython(python, java, output, cache);
        assertTrue(hasOutput(output, "application.", ".pyc"));
        Files.delete(application);
        compilePython(python, java, output, cache);
        assertFalse(Files.exists(vfsSource));
        assertFalse(hasOutput(output, "application.", ".pyc"));
        assertFalse(Files.readString(filesList).contains("/src/application.py"));
        assertFalse(Files.readString(filesList).contains("/src/__pycache__/application."));
    }

    @Test
    void recompilesAllContributorsForAggregatingVisitors(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path one = sources.resolve("One.java");
        Files.writeString(one, """
            import io.micronaut.python.compiler.TestAggregate;
            @TestAggregate
            public class One {}
            """);
        Files.writeString(sources.resolve("Two.java"), """
            import io.micronaut.python.compiler.TestAggregate;
            @TestAggregate
            public class Two {}
            """);
        Path unrelated = sources.resolve("Unrelated.java");
        Files.writeString(unrelated, "public class Unrelated {}\n");

        compileJava(sources, output, cache);
        Set<String> aggregatingInputs = decodeStateList(
            state(cache).getProperty("aggregating.inputs")
        );
        assertTrue(aggregatingInputs.contains(one.toRealPath().toString()));
        assertTrue(aggregatingInputs.contains(sources.resolve("Two.java").toRealPath().toString()));
        assertFalse(aggregatingInputs.contains(unrelated.toRealPath().toString()));
        Path twoClass = output.resolve("Two.class");
        Path aggregate = output.resolve("META-INF/pyronaut/aggregating.txt");
        Files.setLastModifiedTime(twoClass, UNCHANGED_MARKER);
        Files.setLastModifiedTime(aggregate, UNCHANGED_MARKER);

        Files.writeString(unrelated, "public class Unrelated { int changed; }\n");
        compileJava(sources, output, cache);
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(twoClass));
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(aggregate));
        Path unrelatedClass = output.resolve("Unrelated.class");
        Files.setLastModifiedTime(unrelatedClass, UNCHANGED_MARKER);

        Files.writeString(one, """
            import io.micronaut.python.compiler.TestAggregate;
            @TestAggregate
            public class One { int changed; }
            """);
        compileJava(sources, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(twoClass));
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(unrelatedClass));
        String summary = Files.readString(aggregate);
        assertTrue(summary.contains("One"));
        assertTrue(summary.contains("Two"));
        assertFalse(state(cache).getProperty("aggregating.inputs").isBlank());

        Files.delete(sources.resolve("Two.java"));
        compileJava(sources, output, cache);

        summary = Files.readString(output.resolve("META-INF/pyronaut/aggregating.txt"));
        assertTrue(summary.contains("One"));
        assertFalse(summary.contains("Two"));
        assertFalse(Files.exists(twoClass));

        Files.writeString(one, "public class One {}\n");
        compileJava(sources, output, cache);
        assertFalse(Files.exists(output.resolve("META-INF/pyronaut/aggregating.txt")));
    }

    @Test
    void recompilesAllPythonContributorsForAggregatingVisitors(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path one = python.resolve("one.py");
        Files.writeString(one, """
            from io.micronaut.python.compiler import TestAggregate
            @TestAggregate
            class One:
                value: int = 1
            """);
        Files.writeString(python.resolve("two.py"), """
            from io.micronaut.python.compiler import TestAggregate
            @TestAggregate
            class Two:
                value: int = 2
            """);

        compilePython(python, java, output, cache);
        Path aggregate = output.resolve("META-INF/pyronaut/aggregating.txt");
        String summary = Files.readString(aggregate);
        assertTrue(summary.contains("python.One"));
        assertTrue(summary.contains("python.Two"));
        assertTrue(Files.readString(cache.resolve("state.properties"))
            .contains("processor.compatible=true"));

        Files.writeString(one, """
            from io.micronaut.python.compiler import TestAggregate
            @TestAggregate
            class One:
                value: int = 3
            """);
        compilePython(python, java, output, cache);

        summary = Files.readString(aggregate);
        assertTrue(summary.contains("python.One"));
        assertTrue(summary.contains("python.Two"));

        Files.setLastModifiedTime(aggregate, UNCHANGED_MARKER);
        Files.writeString(java.resolve("Helper.java"), "class Helper {}\n");
        compilePython(python, java, output, cache);
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(aggregate));
        summary = Files.readString(aggregate);
        assertTrue(summary.contains("python.One"));
        assertTrue(summary.contains("python.Two"));

        Files.delete(python.resolve("two.py"));
        compilePython(python, java, output, cache);

        summary = Files.readString(aggregate);
        assertTrue(summary.contains("python.One"));
        assertFalse(summary.contains("python.Two"));
    }

    @Test
    void invalidatesForCompilerOptionsCorruptStateAndMissingOutputs(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Files.writeString(sources.resolve("Alpha.java"), "public class Alpha {}\n");
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");

        compileJava(sources, output, cache);
        Path betaClass = output.resolve("Beta.class");
        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);

        compileJava(sources, output, cache, List.of(), "-parameters");
        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));

        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);
        Files.writeString(cache.resolve("state.properties"), "not valid state");
        compileJava(sources, output, cache, List.of(), "-parameters");
        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));

        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);
        Files.delete(output.resolve("Alpha.class"));
        compileJava(sources, output, cache, List.of(), "-parameters");
        assertTrue(Files.isRegularFile(output.resolve("Alpha.class")));
        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));
    }

    @Test
    void invalidatesForClasspathContentChanges(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path classpath = Files.createDirectories(directory.resolve("classpath"));
        Path fingerprintedDependency = classpath.resolve("dependency.version");
        Files.writeString(fingerprintedDependency, "one");
        Files.writeString(sources.resolve("Alpha.java"), "public class Alpha {}\n");
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");

        compileJava(sources, output, cache, List.of(classpath));
        Path betaClass = output.resolve("Beta.class");
        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);

        Files.writeString(fingerprintedDependency, "two");
        compileJava(sources, output, cache, List.of(classpath));

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));
    }

    @Test
    void rejectsStateOutputsOutsideTheTargetDirectory(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = sources.resolve("Alpha.java");
        Files.writeString(alpha, "public class Alpha {}\n");
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");
        compileJava(sources, output, cache);

        Path outside = directory.resolve("outside.class");
        Files.writeString(outside, "unmanaged");
        Properties properties = state(cache);
        properties.setProperty(
            "aggregating.outputs",
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                "../outside.class".getBytes(java.nio.charset.StandardCharsets.UTF_8)
            )
        );
        try (var stateOutput = Files.newOutputStream(cache.resolve("state.properties"))) {
            properties.store(stateOutput, "unsafe incremental state");
        }
        Path betaClass = output.resolve("Beta.class");
        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);
        Files.writeString(alpha, "public class Alpha { int changed; }\n");

        compileJava(sources, output, cache);

        assertTrue(Files.isRegularFile(outside));
        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));
    }

    @Test
    void invalidatesForProcessorPathBootClasspathAndBytecodeMode(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path processorPath = Files.createDirectories(directory.resolve("processor-path"));
        Path bootClasspath = Files.createDirectories(directory.resolve("boot-classpath"));
        Files.writeString(sources.resolve("Alpha.java"), "public class Alpha {}\n");
        Files.writeString(processorPath.resolve("processor.version"), "one");
        Files.writeString(bootClasspath.resolve("boot.version"), "one");

        IncrementalCompilation initial = incrementalState(
            sources,
            output,
            cache,
            processorPath,
            bootClasspath,
            false
        );
        IncrementalCompilation.Plan initialPlan = initial.plan(false);
        assertTrue(initialPlan.fullRebuild());
        initial.prepareOutput(initialPlan);
        initial.complete(initialPlan, IncrementalCompilationTrace.empty());

        assertTrue(incrementalState(
            sources,
            output,
            cache,
            processorPath,
            bootClasspath,
            false
        ).plan(false).upToDate());

        Files.writeString(processorPath.resolve("processor.version"), "two");
        assertTrue(incrementalState(
            sources,
            output,
            cache,
            processorPath,
            bootClasspath,
            false
        ).plan(false).fullRebuild());
        Files.writeString(processorPath.resolve("processor.version"), "one");

        Files.writeString(bootClasspath.resolve("boot.version"), "two");
        assertTrue(incrementalState(
            sources,
            output,
            cache,
            processorPath,
            bootClasspath,
            false
        ).plan(false).fullRebuild());
        Files.writeString(bootClasspath.resolve("boot.version"), "one");

        assertTrue(incrementalState(
            sources,
            output,
            cache,
            processorPath,
            bootClasspath,
            true
        ).plan(false).fullRebuild());
    }

    @Test
    void invalidatesForApplicationSettings(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path processorPath = Files.createDirectories(directory.resolve("processor-path"));
        Path bootClasspath = Files.createDirectories(directory.resolve("boot-classpath"));
        Files.writeString(sources.resolve("Alpha.java"), "public class Alpha {}\n");

        IncrementalCompilation initial = incrementalState(
            sources,
            output,
            cache,
            processorPath,
            bootClasspath,
            false,
            "example.one",
            null
        );
        IncrementalCompilation.Plan initialPlan = initial.plan(false);
        initial.prepareOutput(initialPlan);
        initial.complete(initialPlan, IncrementalCompilationTrace.empty());

        assertTrue(incrementalState(
            sources,
            output,
            cache,
            processorPath,
            bootClasspath,
            false,
            "example.two",
            null
        ).plan(false).fullRebuild());
        assertTrue(incrementalState(
            sources,
            output,
            cache,
            processorPath,
            bootClasspath,
            false,
            "example.one",
            "Alpha"
        ).plan(false).fullRebuild());
    }

    @Test
    void invalidatesStateAfterFailedCompilationAndRepairsOnNextRun(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = sources.resolve("Alpha.java");
        Files.writeString(alpha, "public class Alpha {}\n");
        compileJava(sources, output, cache);

        Files.writeString(alpha, "public class Alpha { syntax error }\n");
        assertThrows(RuntimeException.class, () -> compileJava(sources, output, cache));
        assertFalse(Files.exists(cache.resolve("state.properties")));

        Files.writeString(alpha, "public class Alpha { int repaired; }\n");
        compileJava(sources, output, cache);
        assertTrue(Files.isRegularFile(output.resolve("Alpha.class")));
        assertTrue(Files.isRegularFile(cache.resolve("state.properties")));
    }

    @Test
    void recompilesJavaConstantAndTransitiveDependents(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path constants = sources.resolve("Constants.java");
        Files.writeString(constants, "class Constants { static final int VALUE = 1; }\n");
        Files.writeString(
            sources.resolve("Consumer.java"),
            "class Consumer { int value = Constants.VALUE; }\n"
        );
        Files.writeString(
            sources.resolve("Transitive.java"),
            "class Transitive { Consumer consumer = new Consumer(); }\n"
        );
        compileJava(sources, output, cache);
        Path consumerClass = output.resolve("Consumer.class");
        Path transitiveClass = output.resolve("Transitive.class");
        Files.setLastModifiedTime(consumerClass, UNCHANGED_MARKER);
        Files.setLastModifiedTime(transitiveClass, UNCHANGED_MARKER);

        Files.writeString(constants, "class Constants { static final int VALUE = 2; }\n");
        compileJava(sources, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerClass));
        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(transitiveClass));
    }

    @Test
    void recompilesJavaAnnotationDependents(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path annotation = sources.resolve("Marker.java");
        Files.writeString(annotation, "@interface Marker { int value() default 1; }\n");
        Files.writeString(sources.resolve("Annotated.java"), "@Marker class Annotated {}\n");
        compileJava(sources, output, cache);
        Path annotatedClass = output.resolve("Annotated.class");
        Files.setLastModifiedTime(annotatedClass, UNCHANGED_MARKER);

        Files.writeString(annotation, "@interface Marker { int value() default 2; }\n");
        compileJava(sources, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(annotatedClass));
    }

    @Test
    void recompilesDependentsOfPackagePrivateMembers(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path api = sources.resolve("PackageApi.java");
        Files.writeString(api, """
            class PackageApi {
                int value() { return 1; }
            }
            """);
        Files.writeString(sources.resolve("PackageConsumer.java"), """
            class PackageConsumer {
                int value() { return new PackageApi().value(); }
            }
            """);
        compileJava(sources, output, cache);
        Path consumerClass = output.resolve("PackageConsumer.class");
        Files.setLastModifiedTime(consumerClass, UNCHANGED_MARKER);

        Files.writeString(api, """
            class PackageApi {
                int value() { return 2; }
            }
            """);
        compileJava(sources, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerClass));
    }

    @Test
    void fallsBackToFullCompilationAfterIsolatingProcessorContractViolation(
        @TempDir Path directory
    ) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = sources.resolve("Alpha.java");
        Files.writeString(alpha, "public class Alpha {}\n");
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");

        compileWithContractViolatingProcessor(sources, output, cache);
        Path betaClass = output.resolve("Beta.class");
        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);

        Files.writeString(alpha, "public class Alpha { int changed; }\n");
        compileWithContractViolatingProcessor(sources, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));
        assertTrue(Files.isRegularFile(output.resolve("META-INF/contract-violation.txt")));
    }

    @Test
    void immediatelyRepairsAfterAProcessorStartsViolatingItsIsolatingContract(
        @TempDir Path directory
    ) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = sources.resolve("Alpha.java");
        Files.writeString(alpha, """
            import io.micronaut.python.compiler.TestConditionalIsolate;
            @TestConditionalIsolate(valid = true)
            public class Alpha {}
            """);
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");

        compileJava(sources, output, cache);
        Path betaClass = output.resolve("Beta.class");
        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);
        Files.writeString(output.resolve("stale-output.txt"), "stale");

        Files.writeString(alpha, """
            import io.micronaut.python.compiler.TestConditionalIsolate;
            @TestConditionalIsolate(valid = false)
            public class Alpha { int changed; }
            """);
        compileJava(sources, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));
        assertFalse(Files.exists(output.resolve("stale-output.txt")));
        assertFalse(Boolean.parseBoolean(state(cache).getProperty("processor.compatible")));
    }

    @Test
    void fallsBackToFullCompilationForNonIncrementalProcessor(@TempDir Path directory) throws Exception {
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = sources.resolve("Alpha.java");
        Files.writeString(alpha, "public class Alpha {}\n");
        Files.writeString(sources.resolve("Beta.java"), "public class Beta {}\n");

        compileWithProcessor(sources, output, cache, new TestNonIncrementalProcessor());
        Path betaClass = output.resolve("Beta.class");
        Files.setLastModifiedTime(betaClass, UNCHANGED_MARKER);
        Files.writeString(output.resolve("stale-output.txt"), "stale");

        Files.writeString(alpha, "public class Alpha { int changed; }\n");
        compileWithProcessor(sources, output, cache, new TestNonIncrementalProcessor());

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaClass));
        assertTrue(Files.readString(cache.resolve("state.properties"))
            .contains("processor.compatible=false"));
        assertFalse(Files.exists(output.resolve("stale-output.txt")));
    }

    @Test
    void removesDeletedPythonOutputsAndReprocessesImportDependents(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path dependency = python.resolve("dependency.py");
        Path consumer = python.resolve("consumer.py");
        Files.writeString(dependency, "class Dependency:\n    value: int = 1\n");
        Files.writeString(
            consumer,
            "from dependency import Dependency\nclass Consumer:\n    value: Dependency\n"
        );
        compilePython(python, java, output, cache);
        Path consumerVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/consumer.py"
        );
        Files.setLastModifiedTime(consumerVfs, UNCHANGED_MARKER);

        Files.writeString(dependency, "class Dependency:\n    value: int = 2\n");
        compilePython(python, java, output, cache);
        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerVfs));

        Files.delete(dependency);
        compilePython(python, java, output, cache);
        assertFalse(Files.exists(output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/dependency.py"
        )));
    }

    @Test
    void reprocessesAllPythonSourcesForDynamicRelationships(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("dynamic.py"), """
            import importlib
            class Dynamic:
                value: object = importlib.import_module("alpha")
            """);
        compilePython(python, java, output, cache);
        Path dynamicVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/dynamic.py"
        );
        Files.setLastModifiedTime(dynamicVfs, UNCHANGED_MARKER);

        Files.writeString(alpha, "class Alpha:\n    value: int = 2\n");
        compilePython(python, java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(dynamicVfs));
    }

    @Test
    void getattrOnAnObjectDoesNotForceReprocessingOfEveryPythonSource(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("plain.py"), """
            class Plain:
                value: object = getattr(object(), "value", None)
            """);
        compilePython(python, java, output, cache);
        Path plainVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/plain.py"
        );
        Files.setLastModifiedTime(plainVfs, UNCHANGED_MARKER);

        Files.writeString(alpha, "class Alpha:\n    value: int = 2\n");
        compilePython(python, java, output, cache);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(plainVfs));
    }

    @Test
    void getattrOnAnImportedModuleReprocessesEveryPythonSource(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("dynamic.py"), """
            from alpha import (
                Alpha,
                Alpha as module,  # the name bound on a continuation line still counts
            )
            class Dynamic:
                value: object = getattr(module, "value", None)
            """);
        compilePython(python, java, output, cache);
        Path dynamicVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/dynamic.py"
        );
        Files.setLastModifiedTime(dynamicVfs, UNCHANGED_MARKER);

        Files.writeString(alpha, "class Alpha:\n    value: int = 2\n");
        compilePython(python, java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(dynamicVfs));
    }

    @Test
    void getattrOnAModuleBoundByAnImportClauseReprocessesEveryPythonSource(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("dynamic.py"), """
            import os, alpha as module  # the second clause binds the name getattr reads
            class Dynamic:
                value: object = getattr(module, "Alpha", None)
            """);
        compilePython(python, java, output, cache);
        Path dynamicVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/dynamic.py"
        );
        Files.setLastModifiedTime(dynamicVfs, UNCHANGED_MARKER);

        Files.writeString(alpha, "class Alpha:\n    value: int = 2\n");
        compilePython(python, java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(dynamicVfs));
    }

    @Test
    void getattrOnAModuleBoundOnAContinuedImportLineReprocessesEveryPythonSource(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("dynamic.py"), "import os, \\\n    alpha as module\nclass Dynamic:\n    value: object = getattr(module, \"Alpha\", None)\n");
        compilePython(python, java, output, cache);
        Path dynamicVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/dynamic.py"
        );
        Files.setLastModifiedTime(dynamicVfs, UNCHANGED_MARKER);

        Files.writeString(alpha, "class Alpha:\n    value: int = 2\n");
        compilePython(python, java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(dynamicVfs));
    }

    @Test
    void everyClauseOfADirectImportIsADependency(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Files.writeString(python.resolve("alpha.py"), "class Alpha:\n    value: int = 1\n");
        Path beta = python.resolve("beta.py");
        Files.writeString(beta, "class Beta:\n    value: int = 1\n");
        Files.writeString(python.resolve("user.py"), """
            import alpha, beta
            class User:
                value: beta.Beta = beta.Beta()
            """);
        compilePython(python, java, output, cache);
        Path userVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/user.py"
        );
        Files.setLastModifiedTime(userVfs, UNCHANGED_MARKER);

        // only the second clause's module changes
        Files.writeString(beta, "class Beta:\n    value: int = 2\n");
        compilePython(python, java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(userVfs));
    }

    @Test
    void anImportAfterASemicolonIsADependency(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Files.writeString(python.resolve("alpha.py"), "value = 1\n");
        Path beta = python.resolve("beta.py");
        Files.writeString(beta, "value = 1\n");
        // no type of beta is named, so only the import graph can relate user.py to beta.py
        Path gamma = python.resolve("gamma.py");
        Files.writeString(gamma, "value = 1\n");
        Files.writeString(python.resolve("user.py"), """
            label = "a; b"; import alpha; import beta  # the quoted semicolon is not a statement boundary
            text = \"\"\"a string spanning
            import gamma
            lines\"\"\"; import beta
            class User:
                value: int = beta.value
            """);
        compilePython(python, java, output, cache);
        Path userVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/user.py"
        );
        Files.setLastModifiedTime(userVfs, UNCHANGED_MARKER);

        Files.writeString(beta, "value = 2\n");
        compilePython(python, java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(userVfs));

        // the import inside the string is text, not a dependency: a change to gamma leaves user alone
        Files.setLastModifiedTime(userVfs, UNCHANGED_MARKER);
        Files.writeString(gamma, "value = 2\n");
        compilePython(python, java, output, cache);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(userVfs));
    }

    @Test
    void anArrayDeclarationDefaultOutOfRangeIsRejected(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        // a Python annotation declaration whose int[] default overflows the int range (a Python float is
        // a Java double, so the range check is only observable on the integral members)
        Files.writeString(python.resolve("ratio.py"), """
            from jakarta.inject import Singleton
            @Singleton
            def Ratio(values: list[int] = [1099511627776]):
                def decorator(target):
                    return target
                return decorator
            """);

        RuntimeException failure = assertThrows(RuntimeException.class, () -> compilePython(python, java, output, cache));

        assertTrue(String.valueOf(failure.getMessage()).contains("out of range") || String.valueOf(failure.getCause()).contains("out of range"),
            "expected the int range error, got " + failure);
    }

    @Test
    void aRelativeImportOfANameRelatesOnlyTheModulesThatImportIt(@TempDir Path directory) throws Exception {
        Map<String, String> sources = Map.of(
            "pkg/helpers.py", "def greeting() -> str:\n    return \"one\"\n",
            // nothing but the import relates these two to helpers.py: they name no class of it
            "pkg/named.py", "from .helpers import greeting\nclass Named:\n    value: str = greeting()\n",
            "pkg/aliased.py", "from .helpers import (\n    greeting as hello,  # continued\n)\nclass Aliased:\n    value: str = hello()\n",
            "pkg/sub/nested.py", "from ..helpers import greeting\nclass Nested:\n    value: str = greeting()\n",
            "pkg/unrelated.py", "class Unrelated:\n    value: int = 1\n"
        );

        assertEquals(
            Set.of("pkg/helpers.py", "pkg/named.py", "pkg/aliased.py", "pkg/sub/nested.py"),
            reprocessedBy(directory, sources, "pkg/helpers.py", "def greeting() -> str:\n    return \"two\"\n")
        );
    }

    @Test
    void anImportOfAModuleFromItsPackageRelatesOnlyTheModulesThatImportIt(@TempDir Path directory) throws Exception {
        Map<String, String> sources = Map.of(
            "pkg/beta.py", "value = 1\n",
            "pkg/named.py", "from . import beta\nclass Named:\n    value: int = beta.value\n",
            "pkg/aliased.py", "from . import beta as b\nclass Aliased:\n    value: int = b.value\n",
            "pkg/unrelated.py", "class Unrelated:\n    value: int = 1\n"
        );

        assertEquals(
            Set.of("pkg/beta.py", "pkg/named.py", "pkg/aliased.py"),
            reprocessedBy(directory, sources, "pkg/beta.py", "value = 2\n")
        );
    }

    @Test
    void aClassThePackageInitialiserReExportsRelatesTheModulesThatImportIt(@TempDir Path directory) throws Exception {
        // the compiler generates the package's initialiser, which serves the classes of its modules
        Map<String, String> sources = Map.of(
            "pkg/sub/alpha.py", "class Alpha:\n    value: int = 1\n",
            "pkg/sibling.py", "from .sub import Alpha\nclass Sibling:\n    value: Alpha\n",
            "pkg/sub/near.py", "from . import Alpha as Renamed\nclass Near:\n    value: Renamed\n",
            "pkg/unrelated.py", "class Unrelated:\n    value: int = 1\n"
        );

        assertEquals(
            Set.of("pkg/sub/alpha.py", "pkg/sibling.py", "pkg/sub/near.py"),
            reprocessedBy(directory, sources, "pkg/sub/alpha.py", "class Alpha:\n    value: int = 2\n")
        );
    }

    @Test
    void aChangeReachesEveryModuleOfARelativeImportChain(@TempDir Path directory) throws Exception {
        Map<String, String> sources = Map.of(
            "pkg/models.py", "class Model:\n    value: int = 1\n",
            "pkg/services.py", "from .models import Model\nclass Service(Model):\n    other: int = 1\n",
            "pkg/routes.py", "from .services import Service\nclass Route:\n    value: Service\n",
            "pkg/unrelated.py", "class Unrelated:\n    value: int = 1\n"
        );

        assertEquals(
            Set.of("pkg/models.py", "pkg/services.py", "pkg/routes.py"),
            reprocessedBy(directory, sources, "pkg/models.py", "class Model:\n    value: int = 2\n")
        );
    }

    @Test
    void anEditAtTheEndOfARelativeImportChainReprocessesThatModuleAlone(@TempDir Path directory) throws Exception {
        Map<String, String> sources = Map.of(
            "pkg/models.py", "class Model:\n    value: int = 1\n",
            "pkg/services.py", "from .models import Model\nclass Service(Model):\n    other: int = 1\n",
            "pkg/routes.py", "from .services import Service\nclass Route:\n    value: Service\n"
        );

        assertEquals(
            Set.of("pkg/routes.py"),
            reprocessedBy(directory, sources, "pkg/routes.py", "from .services import Service\nclass Route:\n    value: Service\n    other: int = 2\n")
        );
    }

    @Test
    void anIncrementalCompilationOfARelativeImportChainLeavesWhatACleanOneWrites(@TempDir Path directory) throws Exception {
        // what a dependent is compiled from changes with its dependency: a member it inherits changes its type, one of
        // its fields gains a member, so a plan that left a dependent out would leave its previous stub behind
        Path python = Files.createDirectories(directory.resolve("python/pkg"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path models = python.resolve("models.py");
        Files.writeString(models, "class Model:\n    value: int = 1\n");
        Files.writeString(python.resolve("services.py"), "from .models import Model\nclass Service(Model):\n    other: int = 1\n");
        Files.writeString(python.resolve("routes.py"), "from .services import Service\nclass Route(Service):\n    route: int = 1\n");
        Files.writeString(python.resolve("unrelated.py"), "class Unrelated:\n    value: int = 1\n");
        Path incremental = directory.resolve("incremental-classes");
        compilePython(directory.resolve("python"), java, incremental, directory.resolve("incremental-cache"));

        Files.writeString(models, "class Model:\n    value: str = \"changed\"\n    added: int = 2\n");
        compilePython(directory.resolve("python"), java, incremental, directory.resolve("incremental-cache"));
        Path clean = directory.resolve("clean-classes");
        compilePython(directory.resolve("python"), java, clean, directory.resolve("clean-cache"));

        Map<String, String> incrementalOutputs = textOutputs(incremental);
        assertTrue(incrementalOutputs.keySet().stream().anyMatch(file -> file.endsWith(".java")), incrementalOutputs.keySet().toString());
        assertEquals(textOutputs(clean), incrementalOutputs);
    }

    @Test
    void aNameTheModuleDoesNotBindReprocessesEveryPythonSource(@TempDir Path directory) throws Exception {
        Map<String, String> sources = Map.of(
            "pkg/alpha.py", "class Alpha:\n    value: int = 1\n",
            "pkg/symbols.py", "VALUE = 1\n",
            "pkg/consumer.py", "from .symbols import MISSING\nclass Consumer:\n    value: int = 1\n"
        );

        assertEquals(
            Set.of("pkg/alpha.py", "pkg/symbols.py", "pkg/consumer.py"),
            reprocessedBy(directory, sources, "pkg/alpha.py", "class Alpha:\n    value: int = 2\n")
        );
    }

    @Test
    void aDynamicImportStillReprocessesEveryPythonSourceBesideRelativeImports(@TempDir Path directory) throws Exception {
        Map<String, String> sources = Map.of(
            "pkg/alpha.py", "class Alpha:\n    value: int = 1\n",
            "pkg/consumer.py", "from .alpha import Alpha\nclass Consumer:\n    value: Alpha\n",
            "pkg/dynamic.py", "import importlib\nclass Dynamic:\n    value: object = importlib.import_module(\"pkg.alpha\")\n",
            "pkg/unrelated.py", "class Unrelated:\n    value: int = 1\n"
        );

        assertEquals(
            Set.of("pkg/alpha.py", "pkg/consumer.py", "pkg/dynamic.py", "pkg/unrelated.py"),
            reprocessedBy(directory, sources, "pkg/alpha.py", "class Alpha:\n    value: int = 2\n")
        );
    }

    /**
     * Compiles the sources, replaces one and compiles again.
     *
     * @return The sources the second compilation wrote again, relative to the sources root
     */
    private static Set<String> reprocessedBy(Path directory, Map<String, String> sources, String edited, String content) throws IOException {
        Path python = directory.resolve("python");
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path file = python.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue());
        }
        compilePython(python, java, output, cache);
        Path vfs = output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src");
        for (String source : sources.keySet()) {
            Files.setLastModifiedTime(vfs.resolve(source), UNCHANGED_MARKER);
        }

        Files.writeString(python.resolve(edited), content);
        compilePython(python, java, output, cache);

        Set<String> reprocessed = new HashSet<>();
        for (String source : sources.keySet()) {
            if (!UNCHANGED_MARKER.equals(Files.getLastModifiedTime(vfs.resolve(source)))) {
                reprocessed.add(source);
            }
        }
        return reprocessed;
    }

    /**
     * The Python modules and the generated Java sources under an output, by their path in it.
     */
    private static Map<String, String> textOutputs(Path output) throws IOException {
        Map<String, String> outputs = new TreeMap<>();
        try (var files = Files.walk(output)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String name = output.relativize(file).toString();
                if (name.endsWith(".py") || name.endsWith(".java")) {
                    outputs.put(name, Files.readString(file));
                }
            }
        }
        return outputs;
    }

    @Test
    void aModuleWithAnUnderscoreInItsNameKeepsItsClassWhenItIsReprocessedAlone(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/pkg"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Files.writeString(python.resolve("alpha.py"), """
            from jakarta.inject import Singleton

            @Singleton
            class Alpha:
                value: int = 1
            """);
        Path module = python.resolve("my_module.py");
        String source = """
            from typing import Annotated
            from jakarta.inject import Inject
            from .alpha import Alpha

            alpha: Annotated[Alpha, Inject]

            def greeting() -> str:
                return "%s"
            """;
        Files.writeString(module, source.formatted("one"));
        compilePython(directory.resolve("python"), java, output, cache);
        // the module holds an injection point, so that it is a bean with a class of its own
        Path definition = output.resolve("pkg/$MyModule$Definition.class");
        assertTrue(Files.isRegularFile(definition), "the class of the module");

        Files.writeString(module, source.formatted("two"));
        compilePython(directory.resolve("python"), java, output, cache);

        assertTrue(Files.isRegularFile(definition), "the class of the module is gone");
    }

    @Test
    void aSubmoduleImportedFromItsPackageIsADependency(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        // the package initialiser is generated by the compiler; a source one is refused
        Path pkg = Files.createDirectories(python.resolve("pkg"));
        Path beta = pkg.resolve("beta.py");
        Files.writeString(beta, "value = 1\n");
        // no type of beta is named: only the import edge to pkg.beta, not pkg/__init__.py, can relate them
        Files.writeString(python.resolve("user.py"), """
            from pkg import beta
            class User:
                value: int = beta.value
            """);
        Files.writeString(pkg.resolve("sibling.py"), """
            from . import beta
            class Sibling:
                value: int = beta.value
            """);
        compilePython(python, java, output, cache);
        Path userVfs = output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src/user.py");
        Path siblingVfs = output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src/pkg/sibling.py");
        Files.setLastModifiedTime(userVfs, UNCHANGED_MARKER);
        Files.setLastModifiedTime(siblingVfs, UNCHANGED_MARKER);

        Files.writeString(beta, "value = 2\n");
        compilePython(python, java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(userVfs), "from pkg import beta was not a dependency on pkg/beta.py");
        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(siblingVfs), "from . import beta was not a dependency on pkg/beta.py");
    }

    @Test
    void optimisticModeDoesNotExpandDynamicPythonRelationships(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("dynamic.py"), """
            import importlib
            class Dynamic:
                value: object = importlib.import_module("alpha")
            """);
        compilePython(python, java, output, cache, PythonIncrementalMode.OPTIMISTIC);
        Path dynamicVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/dynamic.py"
        );
        Files.setLastModifiedTime(dynamicVfs, UNCHANGED_MARKER);

        Files.writeString(alpha, "class Alpha:\n    value: int = 2\n");
        compilePython(python, java, output, cache, PythonIncrementalMode.OPTIMISTIC);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(dynamicVfs));
    }

    @Test
    void optimisticModeDoesNotReprocessImportDependentsForBodyOnlyChanges(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path dependency = python.resolve("dependency.py");
        Files.writeString(
            dependency,
            "class Dependency:\n    def value(self) -> int:\n        result = 1\n        return result\n"
        );
        Files.writeString(
            python.resolve("consumer.py"),
            "from dependency import Dependency\nclass Consumer:\n    value: Dependency\n"
        );
        compilePython(python, java, output, cache, PythonIncrementalMode.OPTIMISTIC);
        Path consumerVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/consumer.py"
        );
        Files.setLastModifiedTime(consumerVfs, UNCHANGED_MARKER);

        Files.writeString(
            dependency,
            "class Dependency:\n    def value(self) -> int:\n        result = 2\n        return result\n"
        );
        compilePython(python, java, output, cache, PythonIncrementalMode.OPTIMISTIC);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerVfs));
    }

    @Test
    void optimisticModeReprocessesImportDependentsForDeclarationChanges(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path dependency = python.resolve("dependency.py");
        Files.writeString(dependency, "class Dependency:\n    value: int = 1\n");
        Files.writeString(
            python.resolve("consumer.py"),
            "from dependency import Dependency\nclass Consumer:\n    value: Dependency\n"
        );
        compilePython(python, java, output, cache, PythonIncrementalMode.OPTIMISTIC);
        Path consumerVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/consumer.py"
        );
        Files.setLastModifiedTime(consumerVfs, UNCHANGED_MARKER);

        Files.writeString(dependency, "class Dependency:\n    value: str = \"changed\"\n");
        compilePython(python, java, output, cache, PythonIncrementalMode.OPTIMISTIC);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerVfs));
    }

    @Test
    void optimisticModeReprocessesImportDependentsWhenAParenthesisedInitializerAttributeIsRenamed(@TempDir Path directory) throws Exception {
        assertRenamedInitializerAttributeReprocessesDependents(directory.resolve("line"), "(self.alias) = raw", "(self.other) = raw");
        // the parentheses spread the target over lines
        assertRenamedInitializerAttributeReprocessesDependents(
            directory.resolve("lines"), "(\n            self.alias\n        ) = raw", "(\n            self.other\n        ) = raw");
    }

    private static void assertRenamedInitializerAttributeReprocessesDependents(Path directory, String assignment, String renamed) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path dependency = python.resolve("dependency.py");
        // the processor models (self.alias) = raw as the property alias of the class, however its lines are laid out
        Files.writeString(dependency, "class Dependency:\n    def __init__(self, raw: str):\n        " + assignment + "\n");
        Files.writeString(
            python.resolve("consumer.py"),
            "from dependency import Dependency\nclass Consumer:\n    value: Dependency\n"
        );
        compilePython(python, java, output, cache, PythonIncrementalMode.OPTIMISTIC);
        Path consumerVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/consumer.py"
        );
        Files.setLastModifiedTime(consumerVfs, UNCHANGED_MARKER);

        Files.writeString(dependency, "class Dependency:\n    def __init__(self, raw: str):\n        " + renamed + "\n");
        compilePython(python, java, output, cache, PythonIncrementalMode.OPTIMISTIC);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerVfs));
    }

    @Test
    void doesNotReprocessDynamicPythonSourcesForUnrelatedJavaChanges(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Files.writeString(python.resolve("dynamic.py"), """
            import importlib
            class Dynamic:
                value: object = importlib.import_module("alpha")
            """);
        Path unrelatedJava = java.resolve("Unrelated.java");
        Files.writeString(unrelatedJava, "class Unrelated { int value = 1; }\n");
        compilePython(python, java, output, cache);
        Path dynamicVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/dynamic.py"
        );
        Files.setLastModifiedTime(dynamicVfs, UNCHANGED_MARKER);

        Files.writeString(unrelatedJava, "class Unrelated { int value = 2; }\n");
        compilePython(python, java, output, cache);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(dynamicVfs));
    }

    @Test
    void reprocessesAllPythonSourcesForUnresolvedRelativeImports(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/pkg"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("consumer.py"), """
            from .missing import Missing
            class Consumer:
                value: int = 1
            """);
        compilePython(directory.resolve("python"), java, output, cache);
        Path consumerVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/pkg/consumer.py"
        );
        Files.setLastModifiedTime(consumerVfs, UNCHANGED_MARKER);

        Files.writeString(alpha, "class Alpha:\n    value: int = 2\n");
        compilePython(directory.resolve("python"), java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerVfs));
    }

    @Test
    void reprocessesAllPythonSourcesForRelativeStarImports(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/pkg"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("symbols.py"), "VALUE = 1\n");
        Files.writeString(python.resolve("consumer.py"), """
            from .symbols import *
            class Consumer:
                value: int = VALUE
            """);
        compilePython(directory.resolve("python"), java, output, cache);
        Path consumerVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/pkg/consumer.py"
        );
        Files.setLastModifiedTime(consumerVfs, UNCHANGED_MARKER);

        Files.writeString(alpha, "class Alpha:\n    value: int = 2\n");
        compilePython(directory.resolve("python"), java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerVfs));
    }

    @Test
    void preservesUnchangedSharedPythonPackageOutputs(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/pkg"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        compilePython(directory.resolve("python"), java, output, cache);
        Path initializer = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/pkg/__init__.py"
        );
        Path filesList = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/fileslist.txt"
        );
        List<String> cleanEntries = Files.readAllLines(filesList);
        assertEquals(cleanEntries.stream().sorted().toList(), cleanEntries);
        Files.setLastModifiedTime(initializer, UNCHANGED_MARKER);
        Files.setLastModifiedTime(filesList, UNCHANGED_MARKER);

        Files.writeString(alpha, "class Alpha:\n    value: int = 2\n");
        compilePython(directory.resolve("python"), java, output, cache);

        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(initializer));
        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(filesList));
        assertTrue(Files.readString(filesList).contains("/pkg/__init__.py"));
        assertTrue(decodeStateList(state(cache).getProperty("python.aggregating.outputs")).stream()
            .anyMatch(outputPath -> outputPath.endsWith("/pkg/__init__.py")));
    }

    @Test
    void regeneratesSharedPythonPackageOutputsAfterStructuralChange(@TempDir Path directory)
        throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/pkg"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("beta.py"), "class Beta:\n    value: int = 2\n");
        compilePython(directory.resolve("python"), java, output, cache);
        Path initializer = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/pkg/__init__.py"
        );

        Files.writeString(alpha, """
            class Alpha:
                value: int = 1
            class Added:
                value: int = 3
            """);
        compilePython(directory.resolve("python"), java, output, cache);

        assertTrue(Files.isRegularFile(initializer));
        // the members module of the previous compilation, named after its content, is replaced
        String content = packageMembers(initializer.getParent());
        assertTrue(content.contains("from .alpha import Added"));
        assertTrue(content.contains("from .beta import Beta"));
    }

    @Test
    void filesListNamesNoMembersModuleItsCompilationReplaced(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/pkg"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path alpha = python.resolve("alpha.py");
        Files.writeString(alpha, "class Alpha:\n    value: int = 1\n");
        compilePython(directory.resolve("python"), java, output, cache);
        Path packageOutput = output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src/pkg");
        String replaced = packageMembers(packageOutput);

        Files.writeString(alpha, """
            class Alpha:
                value: int = 1
            class Added:
                value: int = 3
            """);
        compilePython(directory.resolve("python"), java, output, cache);

        assertNotEquals(replaced, packageMembers(packageOutput));
        assertFilesListNamesOnlyOutputs(output);
    }

    @Test
    void filesListNamesNoJavaImportsManifestItsCompilationReplaced(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path application = python.resolve("application.py");
        Files.writeString(application, "from java.util import ArrayList\nvalues = ArrayList()\n");
        compilePython(python, java, output, cache);
        Path manifest = findOutput(output, PythonAnnotationProcessor.JAVA_IMPORTS_MANIFEST_PREFIX, ".py");

        Files.writeString(application, "from java.util import ArrayList, HashMap\nvalues = ArrayList()\nnames = HashMap()\n");
        compilePython(python, java, output, cache);

        assertFalse(Files.exists(manifest));
        assertTrue(Files.isRegularFile(findOutput(output, PythonAnnotationProcessor.JAVA_IMPORTS_MANIFEST_PREFIX, ".py")));
        assertFilesListNamesOnlyOutputs(output);
    }

    /**
     * The virtual file system takes the file list for what the resources hold, and fails on an entry naming a file
     * that is gone.
     */
    private static void assertFilesListNamesOnlyOutputs(Path output) throws IOException {
        List<String> entries = Files.readAllLines(output.resolve("META-INF/GRAALPY-VFS/micronaut-application/fileslist.txt"));
        assertFalse(entries.isEmpty());
        assertEquals(List.of(), entries.stream()
            .filter(entry -> !Files.isRegularFile(output.resolve(entry.substring(1))))
            .toList());
    }

    @Test
    void filesListMatchesThePythonOutputsAfterClassesAndModulesChange(@TempDir Path directory)
        throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/bookshelf"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path widget = python.resolve("widget.py");
        Files.writeString(widget, "class Widget:\n    value: int = 1\n");
        Files.writeString(python.resolve("other.py"), "def helper() -> int:\n    return 1\n");
        compilePython(directory.resolve("python"), java, output, cache);
        assertFilesListMatchesVfs(output);
        Path packageDirectory = output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src/bookshelf");

        // renaming a class replaces the members module of the package, named after its content
        Files.writeString(widget, "class Gadget:\n    value: int = 1\n");
        compilePython(directory.resolve("python"), java, output, cache);
        assertFilesListMatchesVfs(output);
        assertTrue(packageMembers(packageDirectory).contains("from .widget import Gadget"));

        // adding a class
        Files.writeString(widget, "class Gadget:\n    value: int = 1\nclass Sprocket:\n    value: int = 2\n");
        compilePython(directory.resolve("python"), java, output, cache);
        assertFilesListMatchesVfs(output);
        assertTrue(packageMembers(packageDirectory).contains("from .widget import Sprocket"));

        // removing a class
        Files.writeString(widget, "class Sprocket:\n    value: int = 2\n");
        compilePython(directory.resolve("python"), java, output, cache);
        assertFilesListMatchesVfs(output);
        assertFalse(packageMembers(packageDirectory).contains("Gadget"));

        // adding a module with a class, then deleting it
        Path extra = python.resolve("extra.py");
        Files.writeString(extra, "class Extra:\n    value: int = 3\n");
        compilePython(directory.resolve("python"), java, output, cache);
        assertFilesListMatchesVfs(output);
        assertTrue(packageMembers(packageDirectory).contains("from .extra import Extra"));
        Files.delete(extra);
        compilePython(directory.resolve("python"), java, output, cache);
        assertFilesListMatchesVfs(output);
        assertFalse(packageMembers(packageDirectory).contains("Extra"));
    }

    /**
     * Asserts that the VFS file list names exactly the files of the VFS: the GraalPy virtual
     * file system fails to initialise for a listed file that is missing.
     */
    private static void assertFilesListMatchesVfs(Path output) throws IOException {
        Path metaInf = output.resolve("META-INF");
        Path vfsRoot = metaInf.resolve("GRAALPY-VFS/micronaut-application");
        Path filesList = vfsRoot.resolve("fileslist.txt");
        Set<String> files;
        try (var paths = Files.walk(vfsRoot)) {
            files = paths.filter(Files::isRegularFile)
                .filter(path -> !path.equals(filesList))
                .map(path -> "/META-INF/" + metaInf.relativize(path).toString().replace('\\', '/'))
                .collect(Collectors.toCollection(TreeSet::new));
        }
        Set<String> listed = Files.readAllLines(filesList).stream()
            .filter(line -> !line.isBlank())
            .collect(Collectors.toCollection(TreeSet::new));
        assertEquals(files, listed, "fileslist.txt entries of " + vfsRoot);
    }

    /**
     * The members a compilation contributes to a package, written to a module named after
     * its content next to the package initialiser that merges them: exactly one such module
     * is expected, a change of the members replacing the previous one.
     */
    private static String packageMembers(Path packageDirectory) throws IOException {
        List<Path> modules;
        try (var files = Files.list(packageDirectory)) {
            modules = files
                .filter(file -> file.getFileName().toString().startsWith("__micronaut_members_"))
                .sorted()
                .toList();
        }
        assertEquals(1, modules.size(), "members modules of " + packageDirectory + ": " + modules);
        return Files.readString(modules.getFirst());
    }

    @Test
    void propagatesDependenciesAcrossJavaAndPython(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java/example"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path javaDependency = java.resolve("SharedJava.java");
        Files.writeString(javaDependency, """
            package example;
            public class SharedJava { public int value() { return 1; } }
            """);
        Files.writeString(python.resolve("consumer.py"), """
            from example import SharedJava
            class Consumer:
                value: SharedJava
            """);
        Files.writeString(python.resolve("dynamic.py"), """
            import importlib
            class Dynamic:
                value: object = importlib.import_module("alpha")
            """);

        compilePython(python, directory.resolve("java"), output, cache);
        Path consumerVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/consumer.py"
        );
        Path dynamicVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/dynamic.py"
        );
        Files.setLastModifiedTime(consumerVfs, UNCHANGED_MARKER);
        Files.setLastModifiedTime(dynamicVfs, UNCHANGED_MARKER);

        Files.writeString(javaDependency, """
            package example;
            public class SharedJava { public int value() { return 2; } }
            """);
        compilePython(python, directory.resolve("java"), output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerVfs));
        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(dynamicVfs));
    }

    @Test
    void recompilesJavaSourcesThatReferenceGeneratedPythonTypes(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java"));
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path pythonType = python.resolve("alpha.py");
        Files.writeString(pythonType, """
            class Alpha:
                value: int = 1
            """);
        Files.writeString(java.resolve("Consumer.java"), """
            class Consumer {
                python.Alpha value;
            }
            """);

        compilePython(python, java, output, cache);
        Path consumerClass = output.resolve("Consumer.class");
        Files.setLastModifiedTime(consumerClass, UNCHANGED_MARKER);

        Files.writeString(pythonType, """
            class Alpha:
                value: int = 2
            """);
        compilePython(python, java, output, cache);

        assertNotEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(consumerClass));
    }

    @Test
    void changingApplicationSourceDoesNotDeleteUnchangedPythonOutputs(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path java = Files.createDirectories(directory.resolve("java/example"));
        Path javaRoot = directory.resolve("java");
        Path output = directory.resolve("classes");
        Path cache = directory.resolve("incremental");
        Path application = java.resolve("Application.java");
        String escapedPython = python.toString().replace("\\", "\\\\");
        Files.writeString(application, """
            package example;
            import io.micronaut.context.python.annotation.PythonApplication;
            @PythonApplication(src = "%s")
            public class Application {}
            """.formatted(escapedPython));
        Files.writeString(python.resolve("alpha.py"), "class Alpha:\n    value: int = 1\n");
        Files.writeString(python.resolve("beta.py"), "class Beta:\n    value: int = 2\n");

        compilePythonWithApplication(
            python,
            javaRoot,
            output,
            cache,
            "example.Application"
        );
        assertEquals(
            "true",
            state(cache).getProperty("processor.compatible"),
            Files.readString(cache.resolve("state.properties"))
        );
        Path betaVfs = output.resolve(
            "META-INF/GRAALPY-VFS/micronaut-application/src/beta.py"
        );
        Files.setLastModifiedTime(betaVfs, UNCHANGED_MARKER);

        Files.writeString(application, """
            package example;
            import io.micronaut.context.python.annotation.PythonApplication;
            @PythonApplication(src = "%s")
            public class Application { int changed; }
            """.formatted(escapedPython));
        compilePythonWithApplication(
            python,
            javaRoot,
            output,
            cache,
            "example.Application"
        );

        assertTrue(Files.isRegularFile(betaVfs));
        assertEquals(UNCHANGED_MARKER, Files.getLastModifiedTime(betaVfs));
    }

    private static void compileJava(Path sources, Path output, Path cache) {
        compileJava(sources, output, cache, List.of());
    }

    private static void compileJava(Path sources,
                                    Path output,
                                    Path cache,
                                    List<Path> classpath,
                                    String... options) {
        PyronautCompiler.builder()
            .javaSrc(sources.toString())
            .targetDir(output.toFile())
            .classpath(classpath.stream().map(Path::toFile).toList())
            .annotationProcessorPath(classpath.stream().map(Path::toFile).toList())
            .options(List.of(options))
            .incremental(true)
            .incrementalCacheDirectory(cache.toFile())
            .build()
            .compile();
    }

    private static void compileJavaWithPlanCallback(
        Path sources,
        Path output,
        Path cache,
        List<PyronautCompiler.IncrementalCompilationPlan> plans) {
        PyronautCompiler.builder()
            .javaSrc(sources.toString())
            .targetDir(output.toFile())
            .incremental(true)
            .incrementalCacheDirectory(cache.toFile())
            .incrementalCompilationPlanCallback(plans::add)
            .build()
            .compile();
    }

    private static void compilePython(Path python, Path java, Path output, Path cache) {
        compilePython(python, java, output, cache, false);
    }

    private static void compilePython(Path python,
                                      Path java,
                                      Path output,
                                      Path cache,
                                      PythonProcessingSession session) {
        PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .javaSrc(java.toString())
            .targetDir(output.toFile())
            .incremental(true)
            .incrementalCacheDirectory(cache.toFile())
            .pythonProcessingSession(session)
            .build()
            .compile();
    }

    private static void assertPythonControllerAnnotations(Path python,
                                                          Path java,
                                                          Path output,
                                                          Path httpClasspath,
                                                          PythonProcessingSession session) {
        List<Boolean> controllerAnnotations = new ArrayList<>();
        List<Boolean> routeAnnotations = new ArrayList<>();
        PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .javaSrc(java.toString())
            .targetDir(output.toFile())
            .classpath(List.of(httpClasspath.toFile()))
            .annotationProcessorPath(List.of(httpClasspath.toFile()))
            .pythonProcessingSession(session)
            .classElementCallback(type -> {
                if (type.getName().endsWith("Example")) {
                    controllerAnnotations.add(type.isAnnotationPresent("io.micronaut.http.annotation.Controller"));
                    type.getEnclosedElements(io.micronaut.inject.ast.ElementQuery.ALL_METHODS).stream()
                        .filter(method -> method.getName().equals("index"))
                        .forEach(method -> routeAnnotations.add(method.isAnnotationPresent("io.micronaut.http.annotation.Get")));
                }
            })
            .build()
            .compile();
        assertEquals(List.of(true), controllerAnnotations);
        assertEquals(List.of(true), routeAnnotations);
    }

    private static void compilePython(Path python,
                                      Path java,
                                      Path output,
                                      Path cache,
                                      PythonIncrementalMode pythonIncrementalMode) {
        PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .javaSrc(java.toString())
            .targetDir(output.toFile())
            .incremental(true)
            .incrementalCacheDirectory(cache.toFile())
            .pythonIncrementalMode(pythonIncrementalMode)
            .build()
            .compile();
    }

    private static void compilePython(Path python,
                                      Path java,
                                      Path output,
                                      Path cache,
                                      boolean bytecode) {
        PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .javaSrc(java.toString())
            .targetDir(output.toFile())
            .compilePythonBytecode(bytecode)
            .incremental(true)
            .incrementalCacheDirectory(cache.toFile())
            .build()
            .compile();
    }

    private static void compilePythonWithApplication(Path python,
                                                     Path java,
                                                     Path output,
                                                     Path cache,
                                                     String applicationClass) {
        PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .javaSrc(java.toString())
            .applicationClass(applicationClass)
            .targetDir(output.toFile())
            .incremental(true)
            .incrementalCacheDirectory(cache.toFile())
            .build()
            .compile();
    }

    private static IncrementalCompilation incrementalState(Path sources,
                                                           Path output,
                                                           Path cache,
                                                           Path processorPath,
                                                           Path bootClasspath,
                                                           boolean bytecode) {
        return incrementalState(
            sources,
            output,
            cache,
            processorPath,
            bootClasspath,
            bytecode,
            "pyronaut_application",
            null
        );
    }

    private static IncrementalCompilation incrementalState(Path sources,
                                                           Path output,
                                                           Path cache,
                                                           Path processorPath,
                                                           Path bootClasspath,
                                                           boolean bytecode,
                                                           String packageName,
                                                           String applicationClass) {
        return new IncrementalCompilation(
            sources.toString(),
            null,
            null,
            packageName,
            applicationClass,
            output.toFile(),
            cache.toFile(),
            List.of(),
            List.of(bootClasspath.toFile()),
            List.of(processorPath.toFile()),
            List.of("-Amicronaut.processing.incremental=true"),
            bytecode,
            List.of(),
            List.of(),
            PythonIncrementalMode.CONSERVATIVE
        );
    }

    private static Properties state(Path cache) throws Exception {
        Properties properties = new Properties();
        try (var input = Files.newInputStream(cache.resolve("state.properties"))) {
            properties.load(input);
        }
        return properties;
    }

    private static Set<String> sourceOutputs(Path cache, String relativePath) throws Exception {
        Properties state = state(cache);
        for (String property : state.stringPropertyNames()) {
            if (property.endsWith(".relative") && state.getProperty(property).endsWith(relativePath)) {
                String prefix = property.substring(0, property.length() - "relative".length());
                return decodeStateList(state.getProperty(prefix + "outputs"));
            }
        }
        return Set.of();
    }

    private static Set<String> decodeStateList(String value) {
        if (value == null || value.isEmpty()) {
            return Set.of();
        }
        return java.util.Arrays.stream(value.split(","))
            .map(encoded -> new String(
                java.util.Base64.getUrlDecoder().decode(encoded),
                java.nio.charset.StandardCharsets.UTF_8
            ))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static void compileWithContractViolatingProcessor(Path sources,
                                                              Path output,
                                                              Path cache) {
        compileWithProcessor(sources, output, cache, new TestContractViolatingProcessor());
    }

    private static void compileWithProcessor(Path sources,
                                             Path output,
                                             Path cache,
                                             AbstractProcessor processor) {
        PyronautCompiler.builder()
            .javaSrc(sources.toString())
            .targetDir(output.toFile())
            .annotationProcessors(List.of(processor))
            .incremental(true)
            .incrementalCacheDirectory(cache.toFile())
            .build()
            .compile();
    }

    private static Path findOutput(Path output, String nameToken) throws Exception {
        return findOutput(output, nameToken, "");
    }

    private static Path findOutput(Path output, String nameToken, String suffix) throws Exception {
        try (var paths = Files.walk(output)) {
            return paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().contains(nameToken))
                .filter(path -> path.getFileName().toString().endsWith(suffix))
                .findFirst()
                .orElseThrow();
        }
    }

    private static Set<String> functionalInterfaceProviderOutputs(Path output) throws Exception {
        try (var paths = Files.walk(output)) {
            return paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().contains("$PythonFunctionalInterfaces$"))
                .map(path -> output.relativize(path).toString().replace('\\', '/'))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        }
    }

    private static boolean hasOutput(Path output, String nameToken, String suffix) throws Exception {
        try (var paths = Files.walk(output)) {
            return paths.filter(Files::isRegularFile)
                .map(path -> path.getFileName().toString())
                .anyMatch(name -> name.contains(nameToken) && name.endsWith(suffix));
        }
    }

    @SupportedAnnotationTypes("*")
    private static final class SystemPropertyMutatingProcessor extends AbstractProcessor {
        private final String property;

        private SystemPropertyMutatingProcessor(String property) {
            this.property = property;
        }

        @Override
        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
            System.setProperty(property, "changed");
            return false;
        }

        @Override
        public SourceVersion getSupportedSourceVersion() {
            return SourceVersion.latestSupported();
        }
    }

    @SupportedAnnotationTypes("*")
    private static final class TestNonIncrementalProcessor extends AbstractProcessor {
        @Override
        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
            return false;
        }

        @Override
        public SourceVersion getSupportedSourceVersion() {
            return SourceVersion.latestSupported();
        }
    }
}
