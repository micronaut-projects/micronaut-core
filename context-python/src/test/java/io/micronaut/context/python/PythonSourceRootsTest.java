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

import com.oracle.truffle.api.debug.Breakpoint;
import com.oracle.truffle.api.debug.Debugger;
import com.oracle.truffle.api.debug.DebuggerSession;
import io.micronaut.context.ApplicationContext;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLClassLoader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The application modules of the virtual file system are named after their source files on disk when the
 * source roots are configured: in tracebacks, in the stack frames of Python exceptions and in the sources a
 * debugger binds breakpoints to.
 */
final class PythonSourceRootsTest {

    private static final String VFS = "META-INF/GRAALPY-VFS/micronaut-application/";
    private static final String PACKAGE = "source_roots_demo";
    private static final String FRAMES = """
        def fail():
            raise ValueError("from frames")


        def answer():
            result = 42
            return result
        """;
    private static final String COMPILED = """
        value = "source"


        def marker():
            return value
        """;
    private static final String COMPILED_BYTECODE = """
        value = "binary"


        def marker():
            return value
        """;
    private static final String MAIN = """
        def main_fail():
            raise ValueError("from main")
        """;
    /** Writes the checked-hash bytecode cache the compiler writes for a module, compiled from other source text. */
    private static final String WRITE_BYTECODE = """
        def write_bytecode(vfs_path, vfs_src, file_src, compiled_source, checked_source):
            import importlib.util
            import marshal
            import os
            cache = importlib.util.cache_from_source(vfs_path)
            relative = os.path.relpath(cache, os.path.dirname(vfs_path))
            target = os.path.join(os.path.dirname(file_src), relative)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            header = importlib.util.MAGIC_NUMBER + (3).to_bytes(4, 'little') + importlib.util.source_hash(checked_source.encode())
            with open(target, 'wb') as out:
                out.write(header + marshal.dumps(compile(compiled_source, vfs_path, 'exec')))
            return os.path.relpath(target, vfs_src).replace(os.sep, '/')
        write_bytecode
        """;

    @TempDir
    Path directory;

    private Path sources;
    private URLClassLoader classLoader;
    private Engine engine;
    private Context context;

    @BeforeEach
    void setUp() throws IOException {
        Path classes = directory.resolve("classes");
        // the real path: Truffle names a file source after its canonical path
        sources = directory.toRealPath().resolve("python");
        Path vfsSrc = classes.resolve(VFS + "src");
        List<String> files = new ArrayList<>();
        Map<String, String> modules = Map.of(
            PACKAGE + "/__init__.py", "",
            PACKAGE + "/frames.py", FRAMES,
            PACKAGE + "/edited.py", FRAMES,
            PACKAGE + "/extended.py", FRAMES,
            PACKAGE + "/generated.py", FRAMES,
            PACKAGE + "/compiled.py", COMPILED,
            "source_roots_main.py", MAIN
        );
        for (Map.Entry<String, String> module : modules.entrySet()) {
            write(vfsSrc.resolve(module.getKey()), module.getValue());
            files.add(module.getKey());
            if (!module.getKey().endsWith("generated.py")) {
                // the copy on disk the compiler read: only the generated module has none
                write(sources.resolve(module.getKey()), onDisk(module.getKey(), module.getValue()));
            }
        }
        try (Context compiler = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            String vfsPath = "/graalpy_vfs/src/" + PACKAGE + "/compiled.py";
            files.add(compiler.eval(PYTHON, WRITE_BYTECODE)
                .execute(vfsPath, vfsSrc.toString(), vfsSrc.resolve(PACKAGE + "/compiled.py").toString(), COMPILED_BYTECODE, COMPILED)
                .asString());
        }
        // a ZIP archive under the source directory, which an application can put on sys.path
        try (OutputStream out = Files.newOutputStream(vfsSrc.resolve("archive.zip"));
             ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("zipped_demo.py"));
            zip.write("value = 'zipped'\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        files.add("archive.zip");
        StringBuilder filesList = new StringBuilder();
        for (String file : files) {
            filesList.append('/').append(VFS).append("src/").append(file).append('\n');
        }
        write(classes.resolve(VFS + "fileslist.txt"), filesList.toString());
        classLoader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, getClass().getClassLoader());
    }

    @AfterEach
    void tearDown() throws IOException {
        if (context != null) {
            GraalPyContextFactory.closeContext(context);
        }
        if (engine != null) {
            engine.close(true);
        }
        classLoader.close();
    }

    @Test
    void aModuleIsNamedAfterItsSourceFile() throws IOException {
        context = buildContext(sources.toString());
        Value frames = module("frames");
        String file = sources.resolve(PACKAGE).resolve("frames.py").toString();

        assertEquals(file, frames.getMember("fail").getMember("__code__").getMember("co_filename").asString());
        // the module is still known to the runtime by its virtual path
        String virtualPath = frames.getMember("__file__").asString().replace('\\', '/');
        assertTrue(virtualPath.endsWith("/src/" + PACKAGE + "/frames.py"), virtualPath);
        assertFalse(virtualPath.startsWith(sources.toString().replace('\\', '/')), virtualPath);
        // the traceback, and the stack frames Java sees, name the file and the line
        assertEquals(file + ":2", context.eval(PYTHON, """
            import traceback
            import source_roots_demo.frames
            try:
                source_roots_demo.frames.fail()
            except ValueError as e:
                frame = traceback.extract_tb(e.__traceback__)[-1]
            f"{frame.filename}:{frame.lineno}"
            """).asString());
        PolyglotException failure = assertThrows(PolyglotException.class, () -> frames.getMember("fail").execute());
        PolyglotException.StackFrame top = failure.getPolyglotStackTrace().iterator().next();
        assertEquals(file, top.getSourceLocation().getSource().getPath());
        assertEquals(2, top.getSourceLocation().getStartLine());
    }

    @Test
    void theBytecodeOfAModuleIsNamedAfterItsSourceFile() throws IOException {
        context = buildContext(sources.toString());
        Value compiled = module("compiled");
        String file = sources.resolve(PACKAGE).resolve("compiled.py").toString();

        // the module ran the bytecode the compiler wrote, not its source
        assertEquals("binary", compiled.getMember("value").asString());
        assertEquals(file, compiled.getMember("marker").getMember("__code__").getMember("co_filename").asString());
        // the source of deserialized bytecode has no content until an instrument asks for it, and then reads the file
        assertEquals(file, compiled.getMember("marker").getSourceLocation().getSource().getName());
    }

    @Test
    void theMainModuleIsNamedAfterItsSourceFile() throws IOException {
        context = buildContext(sources.toString());

        assertEquals(sources.resolve("source_roots_main.py").toString(), context.eval(PYTHON,
            "import sys; sys.modules['__main__'].main_fail.__code__.co_filename").asString());
    }

    @Test
    void aModuleWithoutTheSameSourceFileKeepsItsVirtualPath() throws IOException {
        context = buildContext(sources.toString());

        for (String name : List.of("edited", "extended", "generated")) {
            Value module = module(name);
            assertEquals(module.getMember("__file__").asString(),
                module.getMember("fail").getMember("__code__").getMember("co_filename").asString(), name);
        }
    }

    @Test
    void aModuleReloadedFromItsSourceIsNamedAfterItsSourceFile() throws IOException {
        context = buildContext(sources.toString());
        module("frames");

        // the import of a module that failed to reload, which compiles its source (see _micronaut_import_from_source)
        assertEquals(sources.resolve(PACKAGE).resolve("frames.py") + " _MicronautSourceRootLoader", context.eval(PYTHON, """
            import importlib
            import sys
            import micronaut_runtime
            micronaut_runtime._micronaut_forget_module(sys.modules['source_roots_demo.frames'])
            micronaut_runtime._micronaut_import_from_source('source_roots_demo.frames')
            reloaded = importlib.import_module('source_roots_demo.frames')
            f"{reloaded.fail.__code__.co_filename} {type(reloaded.__spec__.loader).__name__}"
            """).asString());
    }

    @Test
    void withoutSourceRootsAModuleKeepsItsVirtualPath() throws IOException {
        context = buildContext();
        Value frames = module("frames");

        assertEquals(frames.getMember("__file__").asString(),
            frames.getMember("fail").getMember("__code__").getMember("co_filename").asString());
    }

    @Test
    void aBreakpointOnTheSourceFileSuspendsTheModule() throws IOException {
        Path file = sources.resolve(PACKAGE).resolve("frames.py");

        assertEquals(List.of(file + ":7"), suspensions(file, 7, () -> module("frames").getMember("answer").execute()));
    }

    @Test
    void aBreakpointOnTheSourceFileSuspendsTheBytecodeOfTheModule() throws IOException {
        Path file = sources.resolve(PACKAGE).resolve("compiled.py");

        assertEquals(List.of(file + ":5"), suspensions(file, 5, () -> assertEquals("binary", module("compiled").getMember("marker").execute().asString())));
    }

    @Test
    void aBreakpointOnTheSourceFileSuspendsAFunctionCapturedBeforeAHotPatch() throws IOException {
        Path file = sources.resolve(PACKAGE).resolve("compiled.py");

        assertEquals(List.of(file + ":5"), suspensions(file, 5, () -> {
            Value marker = module("compiled").getMember("marker");
            Value patched = PythonContextRuntime.helper(context, "__micronaut_hot_patch")
                .execute((Object) new String[]{PACKAGE + "/compiled.py"});
            assertTrue(patched.getArrayElement(1).isNull(), () -> "refused: " + patched.getArrayElement(1));
            // the module was patched, not skipped: its original code would hit the breakpoint too
            Value names = patched.getArrayElement(0);
            List<String> patchedNames = new ArrayList<>();
            for (long i = 0; i < names.getArraySize(); i++) {
                patchedNames.add(names.getArrayElement(i).asString());
            }
            assertEquals(List.of(PACKAGE + ".compiled"), patchedNames);
            // the patched code still binds the breakpoint set on the file
            assertEquals("binary", marker.execute().asString());
        }));
    }

    @Test
    void theBytecodeOfAModuleIsKeptWhenItsSourceFileNoLongerValidatesIt() throws IOException {
        context = buildContext(sources.toString());
        Path file = sources.resolve(PACKAGE).resolve("compiled.py");
        // the file held the module's source when compared, and GraalPy refuses the bytecode against it, as when it
        // is saved in between
        context.eval(PYTHON, """
            import __graalpython__
            _load_bytecode_file = __graalpython__.load_bytecode_file
            def _refuse_the_file(bytecode, source, stats):
                return None if source == %s else _load_bytecode_file(bytecode, source, stats)
            __graalpython__.load_bytecode_file = _refuse_the_file
            """.formatted(pythonString(file.toString())));
        Value compiled = module("compiled");

        // the bytecode, checked against the module's source in the virtual file system, not a compilation of that source
        assertEquals("binary", compiled.getMember("value").asString());
        assertEquals(compiled.getMember("__file__").asString(),
            compiled.getMember("marker").getMember("__code__").getMember("co_filename").asString());
    }

    @Test
    void aZipArchiveUnderTheSourceDirectoryImportsThroughZipimport() throws IOException {
        context = buildContext(sources.toString());

        assertEquals("zipped zipimporter", context.eval(PYTHON, """
            import importlib
            import sys
            import micronaut_runtime
            sys.path.append(micronaut_runtime._micronaut_source_roots[0] + "archive.zip")
            zipped = importlib.import_module("zipped_demo")
            f"{zipped.value} {type(zipped.__spec__.loader).__name__}"
            """).asString());
    }

    private static String pythonString(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    /**
     * Runs an action under a debugger session with a breakpoint on a line of a file, the session started before
     * the context, as a debug adapter enabled with the engine is.
     *
     * @return The file and line of every suspension
     */
    private List<String> suspensions(Path file, int line, Runnable action) throws IOException {
        // Instrumenting deserialized bytecode reparses it. GraalPy 25.6.5 reads it again from its file, at an offset
        // the channel of a virtual file system file does not always reach, which fails the bytecode the runtime
        // precompiles for its own modules: the debugger keeps the bytecode in memory instead.
        GraalPyEngineFactory.GraalPyEngineConfiguration engineConfiguration = new GraalPyEngineFactory.GraalPyEngineConfiguration();
        engineConfiguration.builder.allowExperimentalOptions(true).option("python.KeepBytecodeInMemory", "true");
        engine = GraalPyEngineFactory.buildPythonEngine(engineConfiguration);
        List<String> suspended = new ArrayList<>();
        try (DebuggerSession session = Debugger.find(engine).startSession(event ->
            suspended.add(event.getSourceSection().getSource().getPath() + ":" + event.getSourceSection().getStartLine()))) {
            session.install(Breakpoint.newBuilder(file.toUri()).lineIs(line).build());
            context = buildContext(sources.toString());
            action.run();
        }
        return suspended;
    }

    @Test
    void thePropertyConfiguresTheContextsOfTheApplication() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            GraalPyContextConfiguration.SOURCE_ROOTS_PROPERTY, List.of(sources.toString())
        ))) {
            assertEquals(List.of(sources.toString()), applicationContext.getBean(GraalPyContextConfiguration.class).getSourceRoots());
            assertEquals(sources.toString(), applicationContext.getBean(Context.class)
                .eval(PYTHON, "import micronaut_runtime; micronaut_runtime._micronaut_source_roots[1][0]").asString());
        }
    }

    @Test
    void theSystemPropertyConfiguresAContextBuiltOutsideTheApplication() {
        String previous = System.getProperty(GraalPyContextConfiguration.SOURCE_ROOTS_PROPERTY);
        System.setProperty(GraalPyContextConfiguration.SOURCE_ROOTS_PROPERTY, " /a/main/python, ,/a/test/python ");
        try {
            assertEquals(List.of("/a/main/python", "/a/test/python"), new GraalPyContextConfiguration().getSourceRoots());
        } finally {
            if (previous == null) {
                System.clearProperty(GraalPyContextConfiguration.SOURCE_ROOTS_PROPERTY);
            } else {
                System.setProperty(GraalPyContextConfiguration.SOURCE_ROOTS_PROPERTY, previous);
            }
        }
        assertTrue(GraalPyContextConfiguration.sourceRoots(null).isEmpty());
    }

    private Context buildContext(String... sourceRoots) throws IOException {
        if (engine == null) {
            engine = GraalPyEngineFactory.buildPythonEngine();
        }
        GraalPyContextConfiguration configuration = new GraalPyContextConfiguration();
        configuration.setSourceRoots(List.of(sourceRoots));
        return GraalPyContextFactory.buildContext(HostAccess.ALL, engine, classLoader, configuration, "source_roots_main.py");
    }

    private Value module(String name) {
        Value module = context.eval(PYTHON, "import importlib; importlib.import_module('" + PACKAGE + "." + name + "')");
        assertNotNull(module);
        return module;
    }

    /**
     * The copy on disk of a module: edited since it was compiled, with lines put before or after its source.
     */
    private static String onDisk(String module, String source) {
        if (module.endsWith("edited.py")) {
            return "# edited\n" + source;
        }
        return module.endsWith("extended.py") ? source + "# edited\n" : source;
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
