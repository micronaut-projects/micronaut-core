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

import io.micronaut.context.python.annotation.PythonApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PyronautCompilerTest {

    @Test
    void preservesOriginalInlineSourceInTheInMemoryVfs() throws Exception {
        String source = "# debugger comment\r\n\r\nanswer  =  42  # spacing\r\n";
        ClassLoader classLoader = PyronautCompiler.builder()
            .pythonCode(source)
            .build()
            .buildClassLoader();

        try (var input = classLoader.getResourceAsStream(
            "META-INF/GRAALPY-VFS/micronaut-application/src/__main__.py"
        )) {
            assertNotNull(input);
            assertEquals(source, new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void compilesDependencyPythonPackageWithoutExecutingItsInitializer(@TempDir Path directory) throws Exception {
        assertCompilesDependencyPythonImport(directory, "micronaut.library_helper", "micronaut/library_helper/__init__.py");
    }

    @Test
    void compilesDependencyPythonModuleWithoutExecutingIt(@TempDir Path directory) throws Exception {
        assertCompilesDependencyPythonImport(directory, "micronaut.library_module", "micronaut/library_module.py");
    }

    private static void assertCompilesDependencyPythonImport(Path directory, String moduleName, String modulePath) throws Exception {
        String vfs = "META-INF/GRAALPY-VFS/micronaut-application/";
        String resource = vfs + "src/" + modulePath;
        String dependencySource = """
            def helper():
                return "dependency"

            raise AssertionError("Dependency Python must not execute during compilation")
            """;
        String filesList = "/" + vfs + "\n/" + vfs + "src/\n/" + vfs + "src/micronaut/\n";
        if (modulePath.endsWith("/__init__.py")) {
            filesList += "/" + resource.substring(0, resource.lastIndexOf('/') + 1) + "\n";
        }
        filesList += "/" + resource + "\n";
        Path dependency = directory.resolve("python-library.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(dependency))) {
            jar.putNextEntry(new JarEntry(resource));
            jar.write(dependencySource.getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
            jar.putNextEntry(new JarEntry(vfs + "fileslist.txt"));
            jar.write(filesList.getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }

        String source = """
            from %s import helper

            class Consumer:
                def value(self) -> str:
                    return helper()
            """.formatted(moduleName);
        ClassLoader classLoader = PyronautCompiler.builder()
            .pythonCode(source)
            .classpath(List.of(dependency.toFile()))
            .build()
            .buildClassLoader();

        assertNotNull(classLoader.loadClass("pyronaut_application.PyronautMain"));
        assertNotNull(classLoader.getResource(resource));
        try (var input = classLoader.getResourceAsStream(vfs + "src/__main__.py")) {
            assertNotNull(input);
            assertEquals(source, new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void visitsAPythonClassOnceWhenItsAnnotationsAreCopiedForReflection(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path output = Files.createDirectories(directory.resolve("classes"));
        Files.writeString(python.resolve("reflected.py"), """
            from io.micronaut.python.compiler import TestIsolate
            @TestIsolate
            class Reflected:
                value: int = 1
            """);

        // the reflection gate copies @TestIsolate onto the generated Java class; the visitors of the
        // Java round must not visit that class a second time, or the META-INF file is written twice
        PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .targetDir(output.toFile())
            .options(List.of("-Amicronaut.introspection.allowReflection=*"))
            .build()
            .compile();

        assertTrue(Files.isRegularFile(output.resolve("META-INF/pyronaut/isolating-Reflected.txt")));
        try (var classLoader = new URLClassLoader(new URL[] {output.toUri().toURL()}, getClass().getClassLoader())) {
            assertTrue(classLoader.loadClass("python.Reflected").isAnnotationPresent(TestIsolate.class));
        }
    }

    @Test
    void visitsAPythonClassOnceWhenItAllowsReflection(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path output = Files.createDirectories(directory.resolve("classes"));
        Files.writeString(python.resolve("hinted.py"), """
            from io.micronaut.python.compiler import TestIsolate
            from micronaut.core.annotation import AllowsReflection
            @AllowsReflection
            @TestIsolate
            class Hinted:
                value: int = 1
            """);

        PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .targetDir(output.toFile())
            .build()
            .compile();

        assertTrue(Files.isRegularFile(output.resolve("META-INF/pyronaut/isolating-Hinted.txt")));
        try (var classLoader = new URLClassLoader(new URL[] {output.toUri().toURL()}, getClass().getClassLoader())) {
            assertTrue(classLoader.loadClass("python.Hinted").isAnnotationPresent(TestIsolate.class));
        }
    }

    @Test
    void compilesJavaSourcesWithoutPythonApplication(@TempDir Path sourceDirectory) throws Exception {
        Files.writeString(sourceDirectory.resolve("Greeting.java"), "public class Greeting {}\n");

        ClassLoader classLoader = PyronautCompiler.builder()
            .javaSrc(sourceDirectory.toString())
            .build()
            .buildClassLoader();

        Class<?> mainClass = classLoader.loadClass("pyronaut_application.PyronautMain");
        assertNotNull(mainClass.getMethod("main", String[].class));
        assertFalse(mainClass.isAnnotationPresent(PythonApplication.class));
        assertNotNull(classLoader.loadClass("Greeting"));
    }

    @Test
    void loadsApplicationDataProcessorsBeforeLauncherProcessors(@TempDir Path directory) throws Exception {
        Path sourceDirectory = Files.createDirectories(directory.resolve("source/io/micronaut/data/processor"));
        Path source = sourceDirectory.resolve("ProcessorClassLoaderMarker.java");
        Files.writeString(source, """
            package io.micronaut.data.processor;

            public final class ProcessorClassLoaderMarker {
                private ProcessorClassLoaderMarker() {}
                public static String origin() { return "application"; }
            }
            """);
        Path classes = Files.createDirectories(directory.resolve("classes"));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(
            null,
            null,
            null,
            "-d",
            classes.toString(),
            source.toString()
        ));

        Path launcherSourceDirectory = Files.createDirectories(directory.resolve("launcher-source/io/micronaut/data/processor"));
        Path launcherSource = launcherSourceDirectory.resolve("ProcessorClassLoaderMarker.java");
        Files.writeString(launcherSource, """
            package io.micronaut.data.processor;

            public final class ProcessorClassLoaderMarker {
                private ProcessorClassLoaderMarker() {}
                public static String origin() { return "launcher"; }
            }
            """);
        Path launcherClasses = Files.createDirectories(directory.resolve("launcher-classes"));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(
            null,
            null,
            null,
            "-d",
            launcherClasses.toString(),
            launcherSource.toString()
        ));

        Path launcherJar = directory.resolve("launcher-processors.jar");
        try (OutputStream output = Files.newOutputStream(launcherJar);
             JarOutputStream jar = new JarOutputStream(output);
             var paths = Files.walk(launcherClasses)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String entryName = launcherClasses.relativize(path).toString().replace(java.io.File.separatorChar, '/');
                jar.putNextEntry(new JarEntry(entryName));
                Files.copy(path, jar);
                jar.closeEntry();
            }
        }

        Path processorJar = directory.resolve("application-processors.jar");
        try (OutputStream output = Files.newOutputStream(processorJar);
             JarOutputStream jar = new JarOutputStream(output)) {
            try (var paths = Files.walk(classes)) {
                for (Path path : paths.filter(Files::isRegularFile).toList()) {
                    String entryName = classes.relativize(path).toString().replace(java.io.File.separatorChar, '/');
                    jar.putNextEntry(new JarEntry(entryName));
                    Files.copy(path, jar);
                    jar.closeEntry();
                }
            }
        }

        try (URLClassLoader launcherClassLoader = new URLClassLoader(
            new URL[] {launcherJar.toUri().toURL()},
            PyronautCompilerTest.class.getClassLoader());
             URLClassLoader classLoader = (URLClassLoader) PyronautJavaCompiler
                 .createAnnotationProcessorClassLoader(List.of(processorJar.toFile()), launcherClassLoader)) {
            // Parent-first loading is the pre-fix behavior: the launcher's copy wins
            // when both classpaths contain the same processor FQCN.
            Class<?> parentMarker = Class.forName(
                "io.micronaut.data.processor.ProcessorClassLoaderMarker",
                true,
                launcherClassLoader
            );
            assertEquals("launcher", parentMarker.getMethod("origin").invoke(null));

            Class<?> marker = Class.forName(
                "io.micronaut.data.processor.ProcessorClassLoaderMarker",
                true,
                classLoader
            );
            assertEquals("application", marker.getMethod("origin").invoke(null));
        }
    }

    @Test
    void compilesPythonMethodsReturningHttpResponseSubtypes(@TempDir Path sourceDirectory) throws Exception {
        Files.writeString(sourceDirectory.resolve("responses.py"), """
            from micronaut.http import MutableHttpResponse

            class Responses:
                def response(self) -> MutableHttpResponse:
                    return None
            """);

        ClassLoader classLoader = PyronautCompiler.builder()
            .pythonSrc(sourceDirectory.toString())
            .build()
            .buildClassLoader();

        assertNotNull(classLoader.loadClass("pyronaut_application.PyronautMain"));
    }

    @Test
    void compilesPythonListSubclass(@TempDir Path sourceDirectory) throws Exception {
        Files.writeString(sourceDirectory.resolve("candidates.py"), """
            class Candidates(list):
                def __init__(self):
                    super().__init__()
            """);

        Path outputDirectory = Files.createDirectories(sourceDirectory.resolve("output"));
        PyronautCompiler.builder()
            .pythonSrc(sourceDirectory.toString())
            .targetDir(outputDirectory.toFile())
            .build()
            .compile();

        String generated = Files.readString(findGeneratedSource(outputDirectory, "Candidates.java"));
        assertTrue(generated.contains("Object[] toArray()"));
        assertTrue(generated.contains("<T> T[] toArray(T[]"));
    }

    @Test
    void acceptsPackageInitialisersHoldingOnlyADocstring(@TempDir Path directory) throws Exception {
        assertPackageInitialisersHoldingOnlyADocstringAreAccepted(directory, false);
    }

    @Test
    void acceptsPackageInitialisersHoldingOnlyADocstringWhenCompilingIncrementally(@TempDir Path directory) throws Exception {
        // the incremental scanner reads every source, the latin-1 marker included, before the compiler does
        assertPackageInitialisersHoldingOnlyADocstringAreAccepted(directory, true);
    }

    @Test
    void removingAPackageMarkerInAnIncrementalBuildRemovesItsPackageFromTheFilesList(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path plugins = Files.createDirectories(python.resolve("plugins"));
        Files.writeString(plugins.resolve("__init__.py"), "\"\"\"Plugins.\"\"\"\n");
        Path extras = Files.createDirectories(python.resolve("extras"));
        Files.writeString(extras.resolve("__init__.py"), "");
        Path output = Files.createDirectories(directory.resolve("output"));
        PyronautCompiler.Builder builder = PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .targetDir(output.toFile())
            .incremental(true)
            .incrementalCacheDirectory(directory.resolve("cache").toFile());
        builder.build().compile();
        assertTrue(readFilesList(output).stream().anyMatch(entry -> entry.contains("extras/__init__.py")));

        Files.delete(extras.resolve("__init__.py"));
        Files.delete(extras);
        builder.build().compile();

        // the files list is rebuilt after the stale initialiser is deleted, so it names only files on disk
        List<String> entries = readFilesList(output);
        assertTrue(entries.stream().anyMatch(entry -> entry.contains("plugins/__init__.py")), entries::toString);
        assertTrue(entries.stream().noneMatch(entry -> entry.contains("extras/")), entries::toString);
        Path vfsRoot = output.resolve("META-INF/GRAALPY-VFS/micronaut-application");
        for (String entry : entries) {
            String relative = entry.replaceFirst("^/?META-INF/GRAALPY-VFS/micronaut-application/?", "").replaceFirst("^/", "");
            assertTrue(Files.exists(vfsRoot.resolve(relative)), () -> "files list names a missing file: " + entry);
        }
    }

    private static List<String> readFilesList(Path output) throws Exception {
        return Files.readAllLines(output.resolve("META-INF/GRAALPY-VFS/micronaut-application/fileslist.txt")).stream()
            .filter(line -> !line.isBlank())
            .toList();
    }

    private static void assertPackageInitialisersHoldingOnlyADocstringAreAccepted(Path directory, boolean incremental) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path bookshelf = Files.createDirectories(python.resolve("bookshelf"));
        Path catalog = Files.createDirectories(bookshelf.resolve("catalog"));
        Files.writeString(bookshelf.resolve("__init__.py"), "");
        Files.writeString(catalog.resolve("__init__.py"), """
            # The book catalog.
            \"""Books and their authors.\"""
            """);
        Files.writeString(catalog.resolve("book.py"), "class Book:\n    title: str = ''\n");
        Path shelves = Files.createDirectories(bookshelf.resolve("shelves"));
        Files.writeString(shelves.resolve("__init__.py"), "from __future__ import annotations\npass\n");
        Files.writeString(shelves.resolve("shelf.py"), "class Shelf:\n    label: str = ''\n");
        // a package with nothing but its marker
        Path plugins = Files.createDirectories(python.resolve("plugins"));
        Files.writeString(plugins.resolve("__init__.py"), "\"\"\"Plugins are added later.\"\"\"\n");
        // the marker is decoded as its coding declaration says
        Path legacy = Files.createDirectories(python.resolve("legacy"));
        Files.write(legacy.resolve("__init__.py"), "# -*- coding: latin-1 -*-\n\"\"\"Caf\u00e9 helpers.\"\"\"\n".getBytes(StandardCharsets.ISO_8859_1));
        Files.writeString(legacy.resolve("helpers.py"), "def shout(text):\n    return text.upper()\n");

        Path output = Files.createDirectories(directory.resolve("output"));
        PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .targetDir(output.toFile())
            .incremental(incremental)
            .incrementalCacheDirectory(directory.resolve("cache").toFile())
            .build()
            .compile();

        // the generated initialiser stands in for the marker, exporting the classes of the package
        Path initialiser = output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src/bookshelf/catalog/__init__.py");
        assertTrue(Files.readString(initialiser).startsWith("# Generated by the Python compiler."));
        assertFalse(Files.readString(initialiser).contains("Books and their authors."));
        // `pass` and `from __future__` imports also only mark a package
        Path shelvesInitialiser = output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src/bookshelf/shelves/__init__.py");
        assertTrue(Files.readString(shelvesInitialiser).startsWith("# Generated by the Python compiler."));
        // a marked package keeps an initialiser without a module exporting a class: one with only subpackages,
        // one with nothing but its marker and one with only functions
        for (String markedPackage : List.of("bookshelf", "plugins", "legacy")) {
            Path generated = output.resolve("META-INF/GRAALPY-VFS/micronaut-application/src/" + markedPackage + "/__init__.py");
            assertTrue(Files.isRegularFile(generated), markedPackage);
            assertTrue(Files.readString(generated).startsWith("# Generated by the Python compiler."), markedPackage);
        }
    }

    @Test
    void rejectsPackageInitialisersThatOnlyLookLikeMarkers(@TempDir Path directory) throws Exception {
        // a relative import of a sibling module named __future__ is code; an unknown or misplaced future feature
        // is a syntax error that parsing alone does not report
        Map<String, String> initialisers = Map.of(
            "from .__future__ import annotations\n", "[bookshelf/__init__.py] contains code",
            "from __future__ import annotationz\n", "[bookshelf/__init__.py] is not valid Python: future feature annotationz is not defined (line 1)",
            "pass\nfrom __future__ import annotations\n", "[bookshelf/__init__.py] is not valid Python: from __future__ imports must occur at the beginning of the file (line 2)"
        );
        for (Map.Entry<String, String> initialiser : initialisers.entrySet()) {
            Path python = Files.createDirectories(directory.resolve("python-" + initialiser.getValue().hashCode()));
            Path bookshelf = Files.createDirectories(python.resolve("bookshelf"));
            Files.writeString(bookshelf.resolve("__init__.py"), initialiser.getKey());
            Files.writeString(bookshelf.resolve("book.py"), "class Book:\n    title: str = ''\n");

            PyronautCompiler compiler = PyronautCompiler.builder()
                .pythonSrc(python.toString())
                .targetDir(Files.createDirectories(python.resolveSibling(python.getFileName() + "-output")).toFile())
                .build();
            RuntimeException failure = assertThrows(RuntimeException.class, compiler::compile, initialiser.getKey());

            String message = failure.getMessage() + " " + failure.getCause();
            assertTrue(message.contains(initialiser.getValue()), message);
        }
    }

    @Test
    void rejectsPackageInitialisersWithCodeAndSaysWhatToDoInstead(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python"));
        Path bookshelf = Files.createDirectories(python.resolve("bookshelf"));
        Files.writeString(bookshelf.resolve("__init__.py"), "\"\"\"Books.\"\"\"\nfrom .book import Book\n");
        Files.writeString(bookshelf.resolve("book.py"), "class Book:\n    title: str = ''\n");

        PyronautCompiler compiler = PyronautCompiler.builder()
            .pythonSrc(python.toString())
            .targetDir(Files.createDirectories(directory.resolve("output")).toFile())
            .build();
        RuntimeException failure = assertThrows(RuntimeException.class, compiler::compile);

        String message = failure.getMessage() + " " + failure.getCause();
        assertTrue(message.contains("[bookshelf/__init__.py] contains code"), message);
        assertTrue(message.contains("empty or holds only a docstring, pass or from __future__ imports is accepted"), message);
        assertTrue(message.contains("Move the code"), message);
    }

    @Test
    void generatedJavaInterfaceBridgeInvokesPythonMethod(@TempDir Path directory) throws Exception {
        Path javaSource = Files.createDirectories(directory.resolve("java").resolve("callback"));
        Files.writeString(javaSource.resolve("Callback.java"), """
            package callback;

            public interface Callback {
                String invoke(String value);
            }
            """);
        Path pythonSource = Files.createDirectories(directory.resolve("python"));
        Files.writeString(pythonSource.resolve("implementation.py"), """
            from callback import Callback

            class Implementation(Callback):
                def invoke(self, value: str) -> str:
                    return value
            """);
        Path output = Files.createDirectories(directory.resolve("output"));

        PyronautCompiler.builder()
            .javaSrc(directory.resolve("java").toString())
            .pythonSrc(pythonSource.toString())
            .targetDir(output.toFile())
            .build()
            .compile();

        String generated = Files.readString(findGeneratedSource(output, "Implementation.java"));
        assertEquals(1, generated.split("PythonInvocation.invokePythonMethod", -1).length - 1);
    }

    @Test
    void generatedBridgePreservesDefaultAsyncInterfaceMethod(@TempDir Path directory) throws Exception {
        Path javaSource = Files.createDirectories(directory.resolve("java").resolve("callback"));
        Files.writeString(javaSource.resolve("AsyncSender.java"), """
            package callback;

            import io.micronaut.core.naming.Named;
            import java.util.function.Consumer;

            public interface AsyncSender extends Named {
                default String sendAsync(String email) {
                    return sendAsync(email, ignored -> { });
                }

                String sendAsync(String email, Consumer<String> emailRequest);
            }
            """);
        Path pythonSource = Files.createDirectories(directory.resolve("python"));
        Files.writeString(pythonSource.resolve("sender.py"), """
            from callback import AsyncSender

            class Sender(AsyncSender):
                def getName(self) -> str:
                    return "sender"

                def sendAsync(self, email: str, email_request=None) -> str:
                    return email
            """);
        Path output = Files.createDirectories(directory.resolve("output"));

        PyronautCompiler.builder()
            .javaSrc(directory.resolve("java").toString())
            .pythonSrc(pythonSource.toString())
            .targetDir(output.toFile())
            .build()
            .compile();

        String generated = Files.readString(findGeneratedSource(output, "Sender.java"));
        assertEquals(0, generated.split("sendAsync\\(String email\\)", -1).length - 1);
        assertEquals(1, generated.split("sendAsync\\(String email,", -1).length - 1);
    }

    @Test
    void passBodiedClassWithJavaClassAndInterfaceBasesCompilesToClass(@TempDir Path directory) throws Exception {
        Path javaSource = Files.createDirectories(directory.resolve("java").resolve("layout"));
        Files.writeString(javaSource.resolve("Container.java"), """
            package layout;

            public class Container {
            }
            """);
        Files.writeString(javaSource.resolve("Layout.java"), """
            package layout;

            public interface Layout {
                default String describe() {
                    return "layout";
                }
            }
            """);
        Path pythonSource = Files.createDirectories(directory.resolve("python"));
        Files.writeString(pythonSource.resolve("wizard.py"), """
            from layout import Container, Layout

            class WizardLayout(Container, Layout):
                pass
            """);
        Path output = Files.createDirectories(directory.resolve("output"));

        PyronautCompiler.builder()
            .javaSrc(directory.resolve("java").toString())
            .pythonSrc(pythonSource.toString())
            .targetDir(output.toFile())
            .build()
            .compile();

        String generated = Files.readString(findGeneratedSource(output, "WizardLayout.java"));
        assertFalse(generated.contains("interface WizardLayout"), generated);
        assertTrue(generated.contains("class WizardLayout extends Container implements"), generated);
        assertTrue(generated.contains("Layout"), generated);
    }

    @Test
    void compilesParameterizedIntrospectedPythonConfigurationBean(@TempDir Path sourceDirectory) throws Exception {
        Files.writeString(sourceDirectory.resolve("team_configuration.py"), """
            from dataclasses import dataclass, field
            from typing import Annotated

            from micronaut.context.annotation import ConfigurationBuilder, ConfigurationProperties
            from micronaut.core.annotation import Introspected

            @Introspected
            class TeamBuilder:
                value: str | None = None

                def with_name(self, value: str):
                    self.value = value
                    return self

            @Introspected
            @dataclass(frozen=True)
            class TeamId:
                value: str

            @ConfigurationProperties("team")
            @Introspected
            @dataclass(init=False)
            class TeamConfiguration:
                name: str | None = None
                player_names: list[str] = field(default_factory=list)
                builder: Annotated[TeamBuilder, ConfigurationBuilder(prefixes="with_", configurationPrefix="team-admin")] = field(init=False)

                def __init__(self, name: str | None = None, player_names: list[str] | None = None):
                    self.name = name
                    self.player_names = player_names or []
                    self.builder = TeamBuilder()
        """.indent(-4));

        Path outputDirectory = sourceDirectory.resolve("output");
        ClassLoader classLoader = PyronautCompiler.builder()
            .pythonSrc(sourceDirectory.toString())
            .build()
            .buildClassLoader();

        // Compilation must complete for the parameterized configuration shape;
        // the generated application entry point is the stable in-memory output.
        assertNotNull(classLoader.loadClass("pyronaut_application.PyronautMain"));

        Files.createDirectories(outputDirectory);
        PyronautCompiler.builder()
            .pythonSrc(sourceDirectory.toString())
            .targetDir(outputDirectory.toFile())
            .build()
            .compile();
        String generated = Files.readString(findGeneratedSource(outputDirectory, "TeamConfiguration.java"));
        assertTrue(generated.contains("PythonContextRuntime.newInstance"));
        assertTrue(generated.contains("PooledValueCoercible"));
        assertTrue(generated.contains("asPolyglotValue(Context "));
        assertTrue(generated.contains("reconstructPolyglotValue(Context "));
        assertTrue(generated.contains("newUninitializedInstance(arg1,"));
        assertTrue(generated.contains("PythonCoercion.coerceToContext"));

        String frozen = Files.readString(findGeneratedSource(outputDirectory, "TeamId.java"));
        assertTrue(frozen.contains("PooledValueCoercible"));
        assertTrue(frozen.contains("reconstructPolyglotValue(Context "));
        assertTrue(frozen.contains("PythonContextRuntime.setInstanceProperty"));

        String regularClass = Files.readString(findGeneratedSource(outputDirectory, "TeamBuilder.java"));
        assertTrue(regularClass.contains("PooledValueCoercible"));
        assertTrue(regularClass.contains("asPolyglotValue(Context "));
        assertTrue(regularClass.contains("newUninitializedInstance(arg1,"));

    }

    @Test
    void poolsAModuleWhoseOnlyModuleLevelDecoratorsAreNotScopes(@TempDir Path sourceDirectory) throws Exception {
        // A module-level decorator that is not a scope must not cost the module its
        // pooling. @Controller carries @DefaultScope(Singleton), which is a default
        // rather than a declaration, so @ContextPooled is free to override it.
        Files.writeString(sourceDirectory.resolve("routes.py"), """
            from typing import Annotated

            from jakarta.inject import Inject
            from micronaut.http.annotation import Controller, Get

            from greeter import Greeter

            Controller("/module")

            greeter: Annotated[Greeter, Inject]

            @Get("/")
            def module_root() -> str:
                return greeter.greet()
        """.indent(-4));
        // The guard it replaces: a module that declares a scope of its own keeps it.
        Files.writeString(sourceDirectory.resolve("scoped_routes.py"), """
            from typing import Annotated

            from jakarta.inject import Inject
            from jakarta.inject import Singleton
            from micronaut.http.annotation import Controller, Get

            from greeter import Greeter

            Controller("/scoped")
            Singleton()

            greeter: Annotated[Greeter, Inject]

            @Get("/")
            def scoped_root() -> str:
                return greeter.greet()
        """.indent(-4));
        Files.writeString(sourceDirectory.resolve("greeter.py"), """
            from jakarta.inject import Singleton

            @Singleton
            class Greeter:
                def greet(self) -> str:
                    return "hello"
        """.indent(-4));

        Path outputDirectory = sourceDirectory.resolve("output");
        Files.createDirectories(outputDirectory);
        PyronautCompiler.builder()
            .pythonSrc(sourceDirectory.toString())
            .targetDir(outputDirectory.toFile())
            .build()
            .compile();

        String pooled = Files.readString(findGeneratedSource(outputDirectory, "Routes.java"));
        assertTrue(pooled.contains("PooledValueCoercible"), "a module whose decorators are not scopes should be pooled");

        String scoped = Files.readString(findGeneratedSource(outputDirectory, "ScopedRoutes.java"));
        assertFalse(scoped.contains("PooledValueCoercible"), "a module that declares a scope should keep it");
    }

    @Test
    void bridgesAMethodOfAGrandparentGenericInterfaceWithTheClassTypeArgument(@TempDir Path outputDirectory) throws Exception {
        // C binds T to Mid[M], Mid binds M to Left[B] and Left binds B to Top[A]: the bridges of the methods inherited
        // through those levels must return T, as mid() does, or javac reports that C does not implement them
        PyronautCompiler.builder()
            .pythonCode("""
                from abc import ABC, abstractmethod
                from typing import Generic, TypeVar
                A = TypeVar("A")
                B = TypeVar("B")
                M = TypeVar("M")
                T = TypeVar("T")
                class Top(ABC, Generic[A]):
                    @abstractmethod
                    def top(self) -> A: ...
                class Left(Top[B], Generic[B]):
                    @abstractmethod
                    def left(self) -> B: ...
                class Mid(Left[M], Generic[M]):
                    @abstractmethod
                    def mid(self) -> M: ...
                class C(Mid[T], Generic[T]):
                    def other(self) -> str:
                        return "x"
                """)
            .targetDir(outputDirectory.toFile())
            .build()
            .compile();

        String stub = Files.readString(findGeneratedSource(outputDirectory, "C.java"));
        assertTrue(stub.contains("T top()"), stub);
        assertTrue(stub.contains("T left()"), stub);
        assertTrue(stub.contains("T mid()"), stub);
    }

    @Test
    void bridgesAGenericInterfaceMethodWhoseTypeArgumentNamesAVariableOfTheClass(@TempDir Path outputDirectory) throws Exception {
        // the resolved top() already returns Optional<T>, in the variables of C: resolving it again against the
        // arguments of Left[Optional[T]] declared Optional<Optional> top(), which does not implement top()
        PyronautCompiler.builder()
            .pythonCode("""
                from abc import ABC, abstractmethod
                from typing import Generic, TypeVar
                from java.util import Optional
                A = TypeVar("A")
                T = TypeVar("T")
                class Top(ABC, Generic[A]):
                    @abstractmethod
                    def top(self) -> A: ...
                class Left(Top[A], Generic[A]):
                    @abstractmethod
                    def left(self) -> A: ...
                class C(Left[Optional[T]], Generic[T]):
                    def other(self) -> str:
                        return "x"
                class D(Top[Optional[A]], Generic[A]):
                    def other(self) -> str:
                        return "x"
                """)
            .targetDir(outputDirectory.toFile())
            .build()
            .compile();

        String c = Files.readString(findGeneratedSource(outputDirectory, "C.java"));
        assertTrue(c.contains("Optional<T> top()"), c);
        assertTrue(c.contains("Optional<T> left()"), c);
        String d = Files.readString(findGeneratedSource(outputDirectory, "D.java"));
        assertTrue(d.contains("Optional<A> top()"), d);
    }

    @Test
    void bridgesAGenericInterfaceMethodWhoseArgumentNamesAnotherVariableOfTheInterface(@TempDir Path outputDirectory) throws Exception {
        // C binds the A of Top to Optional[B], in its own B, and the B of Top to str: accept(A) is accept(Optional<B>),
        // not accept(Optional<String>), which would not implement it
        PyronautCompiler.builder()
            .pythonCode("""
                from abc import ABC, abstractmethod
                from typing import Generic, TypeVar
                from java.util import Optional
                A = TypeVar("A")
                B = TypeVar("B")
                class Top(ABC, Generic[A, B]):
                    @abstractmethod
                    def accept(self, value: A) -> None: ...
                    @abstractmethod
                    def second(self) -> B: ...
                class C(Top[Optional[B], str], Generic[B]):
                    def other(self) -> str:
                        return "x"
                """)
            .targetDir(outputDirectory.toFile())
            .build()
            .compile();

        String stub = Files.readString(findGeneratedSource(outputDirectory, "C.java"));
        assertTrue(stub.contains("accept(Optional<B> value)"), stub);
        assertTrue(stub.contains("String second()"), stub);
    }

    @Test
    @org.junit.jupiter.api.Timeout(300)
    void classifiesTheBasesOfADeepChainOfPythonInterfacesOnce(@TempDir Path outputDirectory) throws Exception {
        // whether a class is an interface depends on whether its bases are: asking a base twice per level would
        // double the work at every level of the chain
        StringBuilder code = new StringBuilder("""
            from abc import ABC, abstractmethod
            class I0(ABC):
                @abstractmethod
                def m0(self) -> str: ...
            """);
        int depth = 20;
        for (int i = 1; i < depth; i++) {
            code.append("class I").append(i).append("(I").append(i - 1).append("):\n")
                .append("    @abstractmethod\n")
                .append("    def m").append(i).append("(self) -> str: ...\n");
        }
        PyronautCompiler.builder()
            .pythonCode(code.toString())
            .targetDir(outputDirectory.toFile())
            .build()
            .compile();

        String stub = Files.readString(findGeneratedSource(outputDirectory, "I" + (depth - 1) + ".java"));
        assertTrue(stub.contains("interface I" + (depth - 1) + " extends"), stub);
    }

    @Test
    void passBodiedClassWithPythonClassAndGenericInterfaceBasesCompilesToClass(@TempDir Path outputDirectory) throws Exception {
        // an interface cannot extend Base: compiling C to an interface would drop it
        PyronautCompiler.builder()
            .pythonCode("""
                from abc import ABC, abstractmethod
                from typing import Generic, TypeVar
                A = TypeVar("A")
                T = TypeVar("T")
                class Base:
                    def base(self) -> str:
                        return "b"
                class Top(ABC, Generic[A]):
                    @abstractmethod
                    def top(self) -> A: ...
                class Left(Top[A], Generic[A]):
                    @abstractmethod
                    def left(self) -> A: ...
                class C(Base, Left[T], Generic[T]):
                    pass
                """)
            .targetDir(outputDirectory.toFile())
            .build()
            .compile();

        String stub = Files.readString(findGeneratedSource(outputDirectory, "C.java"));
        assertFalse(stub.contains("interface C"), stub);
        assertTrue(stub.contains("class C<T> extends Base implements"), stub);
        assertTrue(stub.contains("Left<T>"), stub);
    }

    @Test
    void optionallyIncludesPythonBytecodeInTheInMemoryVfs() throws Exception {
        ClassLoader classLoader = PyronautCompiler.builder()
            .pythonCode("answer = 42")
            .compilePythonBytecode(true)
            .build()
            .buildClassLoader();

        String filesList;
        try (var input = classLoader.getResourceAsStream("META-INF/GRAALPY-VFS/micronaut-application/fileslist.txt")) {
            assertNotNull(input);
            filesList = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(filesList.contains("__main__.py"));
        assertTrue(filesList.contains("__pycache__/__main__."));
        assertTrue(filesList.contains(".pyc"));
    }

    @Test
    void theBytecodeOptionOfTheCompilerOptionsTurnsBytecodeOnAndOff() throws Exception {
        // a compiler that compiles a project again in process passes the setting of the build that compiled it first
        String on = filesList(PyronautCompiler.builder()
            .pythonCode("answer = 42")
            .options(java.util.List.of("-A" + io.micronaut.python.processing.PythonAnnotationProcessor.BYTECODE_OPTION + "=true"))
            .build()
            .buildClassLoader());
        assertTrue(on.contains("__pycache__/__main__."), on);
        String off = filesList(PyronautCompiler.builder()
            .pythonCode("answer = 42")
            .compilePythonBytecode(true)
            .options(java.util.List.of("-A" + io.micronaut.python.processing.PythonAnnotationProcessor.BYTECODE_OPTION + "=false"))
            .build()
            .buildClassLoader());
        assertFalse(off.contains(".pyc"), off);
        // declared, so that javac does not report it as an option no processor recognised
        assertTrue(new io.micronaut.python.processing.PythonAnnotationProcessor().getSupportedOptions()
            .contains(io.micronaut.python.processing.PythonAnnotationProcessor.BYTECODE_OPTION));
    }

    private static String filesList(ClassLoader classLoader) throws Exception {
        try (var input = classLoader.getResourceAsStream("META-INF/GRAALPY-VFS/micronaut-application/fileslist.txt")) {
            assertNotNull(input);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void leavesPythonBytecodeOutOfTheInMemoryVfsByDefault() throws Exception {
        ClassLoader classLoader = PyronautCompiler.builder()
            .pythonCode("answer = 42")
            .build()
            .buildClassLoader();

        String filesList;
        try (var input = classLoader.getResourceAsStream("META-INF/GRAALPY-VFS/micronaut-application/fileslist.txt")) {
            assertNotNull(input);
            filesList = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(filesList.contains("__main__.py"));
        assertFalse(filesList.contains(".pyc"));
    }

    private static Path findGeneratedSource(Path outputDirectory, String fileName) throws Exception {
        try (var paths = Files.walk(outputDirectory)) {
            return paths
                .filter(path -> path.getFileName().toString().equals(fileName))
                .findFirst()
                .orElseThrow();
        }
    }
}
