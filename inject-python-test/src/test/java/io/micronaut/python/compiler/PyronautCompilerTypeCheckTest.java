package io.micronaut.python.compiler;

import io.micronaut.python.processing.diagnostic.PythonDiagnostic;
import io.micronaut.python.processing.typecheck.TypeCheckMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PyronautCompilerTypeCheckTest {

    @Test
    void theTypeCheckModeIsPassedAsAProcessorOptionAndDiagnosticsReachTheCallback() {
        List<PythonDiagnostic> diagnostics = new ArrayList<>();

        PyronautCompiler compiler = PyronautCompiler.builder()
            .pythonCode("""
                from jakarta.inject import Singleton
                from java.util import NoSuchList

                @Singleton
                class Service:
                    def run(self) -> str:
                        return "x"
                """)
            .typeCheck(TypeCheckMode.ERROR)
            .pythonDiagnosticCallback(diagnostics::add)
            .build();
        RuntimeException exception = assertThrows(RuntimeException.class, compiler::buildClassLoader);

        assertTrue(exception.getMessage().contains("[python:unresolved-import]"), exception.getMessage());
        assertEquals(1, diagnostics.size());
        PythonDiagnostic diagnostic = diagnostics.get(0);
        assertEquals("unresolved-import", diagnostic.rule());
        assertEquals(PythonDiagnostic.Kind.ERROR, diagnostic.kind());
        assertNotNull(diagnostic.span());
        assertEquals(2, diagnostic.span().line());
    }

    @Test
    void checkedSourcesWithoutProblemsCompileInEveryMode() {
        for (TypeCheckMode mode : TypeCheckMode.values()) {
            ClassLoader classLoader = PyronautCompiler.builder()
                .pythonCode("""
                    from jakarta.inject import Singleton
                    from micronaut.context.python.annotation import TypeChecked

                    @Singleton
                    @TypeChecked
                    class Service:
                        def run(self) -> str:
                            return "x"

                        @TypeChecked(False)
                        def legacy(self) -> str:
                            return "y"
                    """)
                .typeCheck(mode)
                .build()
                .buildClassLoader();
            assertNotNull(classLoader, mode.name());
        }
    }

    @Test
    void theSwitchImportedFromPyronautBuildPlainOrAliasedChecksTheFunction() {
        List<PythonDiagnostic> diagnostics = new ArrayList<>();
        PyronautCompiler compiler = PyronautCompiler.builder()
            .pythonCode("""
                from jakarta.inject import Singleton
                from java.util import ArrayList
                from pyronaut.build import TypeChecked
                from pyronaut.build import TypeChecked as Checked

                @Singleton
                class Service:
                    @TypeChecked
                    def plain(self) -> int:
                        values = ArrayList()
                        values.plainMissing()
                        return values.size()

                    @Checked
                    def aliased(self) -> int:
                        values = ArrayList()
                        values.aliasedMissing()
                        return values.size()

                    def unchecked(self) -> int:
                        values = ArrayList()
                        values.uncheckedMissing()
                        return values.size()
                """)
            .typeCheck(TypeCheckMode.OFF)
            .pythonDiagnosticCallback(diagnostics::add)
            .build();
        // a switch under mode off checks at error severity
        assertThrows(RuntimeException.class, compiler::buildClassLoader);

        String messages = diagnostics.stream().map(PythonDiagnostic::message).toList().toString();
        assertEquals(2, diagnostics.size(), messages);
        assertTrue(messages.contains("[plainMissing]"), messages);
        assertTrue(messages.contains("[aliasedMissing]"), messages);
    }

    @Test
    void anUnknownModeIsRejectedWithAClearMessage() {
        PyronautCompiler compiler = PyronautCompiler.builder()
            .pythonCode("answer = 42")
            .options(List.of("-A" + TypeCheckMode.OPTION + "=strict"))
            .build();
        RuntimeException exception = assertThrows(RuntimeException.class, compiler::buildClassLoader);

        assertTrue(exception.getMessage().contains("Unknown value [strict] of the option micronaut.python.typecheck"), exception.getMessage());
    }

    @Test
    void crossModuleCalleeReturnHintResolvesInCalleeModule(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/demo"));
        Path output = Files.createDirectories(directory.resolve("classes"));
        Files.writeString(python.resolve("provider.py"), """
            from java.util import ArrayList

            class Provider:
                def make(self) -> ArrayList:
                    return ArrayList()
            """);
        Files.writeString(python.resolve("consumer.py"), """
            from micronaut.context.python.annotation import TypeChecked
            from demo.provider import Provider

            @TypeChecked
            class Consumer:
                def check(self) -> int:
                    items = Provider().make()
                    items.noSuchMember()
                    return items.size()
            """);

        List<PythonDiagnostic> diagnostics = new ArrayList<>();
        PyronautCompiler compiler = PyronautCompiler.builder()
            .pythonSrc(directory.resolve("python").toString())
            .targetDir(output.toFile())
            .typeCheck(TypeCheckMode.ERROR)
            .pythonDiagnosticCallback(diagnostics::add)
            .build();
        assertThrows(RuntimeException.class, compiler::compile);

        String messages = diagnostics.stream().map(PythonDiagnostic::message).toList().toString();
        assertTrue(messages.contains("[noSuchMember]"), messages);
    }

    @Test
    void crossModuleKeywordOnlyHintResolvesAnAliasOfTheCalleeModule(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/demo"));
        Files.writeString(python.resolve("provider.py"), """
            from java.util import ArrayList as Items

            class Provider:
                def take(self, *, items: Items) -> int:
                    return 0
            """);
        // Items is a name of the provider's module only: the consumer does not import it
        Files.writeString(python.resolve("consumer.py"), """
            from java.util import ArrayList
            from demo.provider import Provider

            class Consumer:
                def check(self) -> int:
                    fine = Provider().take(items=ArrayList())
                    return Provider().take(items="text")
            """);

        List<PythonDiagnostic> diagnostics = compileChecked(directory);

        assertEquals(List.of("argument-type"), diagnostics.stream().map(PythonDiagnostic::rule).toList(), diagnostics.toString());
        assertTrue(diagnostics.get(0).message().contains("expects [ArrayList]"), diagnostics.get(0).message());
        assertEquals(7, diagnostics.get(0).span().line());
    }

    @Test
    void anInheritedMethodHintResolvesInTheModuleOfTheBase(@TempDir Path directory) throws Exception {
        Path python = Files.createDirectories(directory.resolve("python/demo"));
        Files.writeString(python.resolve("base.py"), """
            from java.util import ArrayList as Items

            class Base:
                def take(self, *, items: Items) -> int:
                    return 0

                def make(self, items: Items) -> Items:
                    return items
            """);
        // the subclass's module binds the same alias to another type
        Files.writeString(python.resolve("sub.py"), """
            from java.util import HashMap as Items
            from demo.base import Base

            class Sub(Base):
                def other(self) -> Items:
                    return Items()
            """);
        Files.writeString(python.resolve("consumer.py"), """
            from java.util import ArrayList
            from demo.sub import Sub

            class Consumer:
                def check(self) -> int:
                    fine = Sub().take(items=ArrayList())
                    made = Sub().make(ArrayList())
                    made.ensureCapacity(2)
                    return Sub().take(items="text")
            """);

        List<PythonDiagnostic> diagnostics = compileChecked(directory);

        assertEquals(List.of("argument-type"), diagnostics.stream().map(PythonDiagnostic::rule).toList(), diagnostics.toString());
        assertTrue(diagnostics.get(0).message().contains("expects [ArrayList]"), diagnostics.get(0).message());
        assertEquals(9, diagnostics.get(0).span().line());
    }

    private static List<PythonDiagnostic> compileChecked(Path directory) throws Exception {
        Path output = Files.createDirectories(directory.resolve("classes"));
        List<PythonDiagnostic> diagnostics = new ArrayList<>();
        PyronautCompiler compiler = PyronautCompiler.builder()
            .pythonSrc(directory.resolve("python").toString())
            .targetDir(output.toFile())
            .typeCheck(TypeCheckMode.ERROR)
            .pythonDiagnosticCallback(diagnostics::add)
            .build();
        try {
            compiler.compile();
        } catch (RuntimeException ignored) {
            // the diagnostics of a failing compilation are what the tests read
        }
        return diagnostics;
    }
}
