package io.micronaut.dev;

import io.micronaut.dev.compile.CompilationResult;
import io.micronaut.dev.compile.CompileDiagnostic;
import io.micronaut.dev.compile.SourceKind;
import io.micronaut.dev.manifest.DevManifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CompilationsTest {

    @Test
    void theWarningsOfACompilationThatSucceededAreShownAndTheNotesAreNot() {
        Path source = Path.of("/project/src/app/Hello.java");
        CompilationResult compiled = new CompilationResult(CompilationResult.Status.SUCCESS, List.of(
            new CompileDiagnostic(CompileDiagnostic.Severity.WARNING, "  the property is deprecated\n", source, 12, 4),
            new CompileDiagnostic(CompileDiagnostic.Severity.NOTE, "Some input files use unchecked operations", null, 0, 0),
            new CompileDiagnostic(CompileDiagnostic.Severity.WARNING, "a file is of no known language", source, 0, 0),
            new CompileDiagnostic(CompileDiagnostic.Severity.WARNING, "1 test file(s) are not compiled", null, 0, 0)), Set.of(source), Set.of(), Duration.ZERO);

        assertEquals(List.of(source + ":12: the property is deprecated", source + ": a file is of no known language", "1 test file(s) are not compiled"),
            Compilations.warnings(SourceKind.JAVA, compiled));
        assertEquals(List.of(), Compilations.warnings(SourceKind.JAVA, new CompilationResult(CompilationResult.Status.NOTHING_TO_DO, List.of(), Set.of(), Set.of(), Duration.ZERO)));
    }

    @Test
    void theTypeScriptSourcesCompileAgainstTheSiblingsAsTheyWereEditedFirst(@TempDir Path directory) {
        Properties properties = new Properties();
        properties.setProperty("micronaut.dev.main-class", "example.Application");
        properties.setProperty("micronaut.dev.reloadable", "build/classes");
        properties.setProperty("micronaut.dev.sources.java", "src/main/java,../lib/src/main/java");
        properties.setProperty("micronaut.dev.sources.typescript", "src/main/typescript");
        properties.setProperty("micronaut.dev.compile.java.output", "build/classes/java");
        properties.setProperty("micronaut.dev.compile.typescript.output", "build/classes/typescript");
        properties.setProperty("micronaut.dev.compile-classpath", "../lib/build/classes");
        properties.setProperty(DevManifest.SIBLING_SOURCES, "../lib/src/main/java");
        properties.setProperty(DevManifest.SIBLING_OUTPUT, "build/micronaut-dev/siblings");
        DevManifest manifest = DevManifest.of(directory, properties);

        // the edited classes of the siblings, ahead of their build output, and the classes of the Java sources
        assertEquals(List.of(directory.resolve("build/micronaut-dev/siblings/classes"), directory.resolve("../lib/build/classes").normalize(),
            directory.resolve("build/classes/java")), Compilations.compileClasspath(manifest, SourceKind.TYPESCRIPT));
        assertEquals(List.of(directory.resolve("../lib/build/classes").normalize()), Compilations.compileClasspath(manifest, SourceKind.JAVA));
    }

    @Test
    void ofManyWarningsTheFirstAreShownAndTheOthersCounted() {
        List<CompileDiagnostic> diagnostics = new ArrayList<>();
        for (int i = 1; i <= 25; i++) {
            diagnostics.add(new CompileDiagnostic(CompileDiagnostic.Severity.WARNING, "warning " + i, null, 0, 0));
        }
        List<String> shown = Compilations.warnings(SourceKind.KOTLIN, new CompilationResult(CompilationResult.Status.SUCCESS, diagnostics, Set.of(), Set.of(), Duration.ZERO));

        assertEquals(21, shown.size());
        assertEquals("warning 20", shown.get(19));
        assertEquals("and 5 more warning(s) of the kotlin compilation", shown.get(20));
    }
}
