package io.micronaut.dev.typescript;

import io.micronaut.dev.DevRuntime;
import io.micronaut.dev.compile.CompilationResult;
import io.micronaut.dev.compile.CompileDiagnostic;
import io.micronaut.dev.compile.SourceKind;
import io.micronaut.dev.compile.TypeScriptSourceCompiler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TypeScriptSourceCompilerTest {

    @TempDir
    Path project;

    private final TypeScriptSourceCompiler compiler = new TypeScriptSourceCompiler();

    @AfterEach
    void close() {
        compiler.close();
    }

    @Test
    void theCompilerIsAvailableAndRegisteredForTypeScriptAndCompilesNoOtherLanguageJointly() {
        assertTrue(compiler.isAvailable());
        assertEquals(Set.of(SourceKind.TYPESCRIPT), compiler.kinds());
        assertEquals(Set.of(), compiler.jointKinds());
        assertInstanceOf(TypeScriptSourceCompiler.class, DevRuntime.availableCompilers().get(SourceKind.TYPESCRIPT));
    }

    @Test
    void theKindTakesModulesDeclarationsAndTestFilesAndNothingElse() {
        assertTrue(SourceKind.TYPESCRIPT.matches(Path.of("app/hello.ts")));
        assertTrue(SourceKind.TYPESCRIPT.matches(Path.of("app/shapes.d.ts")));
        assertTrue(SourceKind.TYPESCRIPT.matches(Path.of("app/hello.test.ts")));
        assertTrue(SourceKind.TYPESCRIPT.matches(Path.of("app/hello.spec.ts")));
        assertFalse(SourceKind.TYPESCRIPT.matches(Path.of("app/__snapshots__/hello.test.ts.snap")));
        assertFalse(SourceKind.TYPESCRIPT.matches(Path.of("app/hello.js")));
        assertEquals(SourceKind.TYPESCRIPT, SourceKind.of("typescript").orElseThrow());
    }

    @Test
    void theSourcesAreCompiledAgainstTheJavaClassesAndAnEditReplacesTheOutputsItChanges() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        Path out = fixture.classOutput();

        CompilationResult full = compiler.compile(fixture.request(Set.of(), Set.of()).asFull());

        assertEquals(CompilationResult.Status.SUCCESS, full.status(), full.diagnostics().toString());
        assertEquals(Set.of(fixture.hello()), full.compiledSources());
        assertTrue(Files.exists(out.resolve("app/Greeter.class")));
        assertTrue(Files.exists(out.resolve("app/$Greeter$Definition.class")));
        assertTrue(Files.exists(out.resolve("app/HelloController.class")));
        assertTrue(Files.exists(out.resolve("app/$HelloController$Definition.class")));
        assertTrue(full.compiledClasses().containsAll(Set.of("app.Greeter", "app.HelloController")), full.compiledClasses().toString());
        assertTrue(Files.readString(fixture.module("app/hello.ts")).contains("\" one\""));
        // the Java classes are read and not written
        assertFalse(Files.exists(out.resolve("base/Salutation.class")));
        // nor what a native image is told of the modules, which an application on the JVM does not read
        assertFalse(Files.exists(out.resolve("META-INF/native-image")));

        // an edit of a body: the module is replaced, and no class changes
        Map<String, byte[]> classes = classes(out);
        fixture.writeHello("two");
        CompilationResult edit = compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of()));
        assertEquals(CompilationResult.Status.SUCCESS, edit.status(), edit.diagnostics().toString());
        assertTrue(Files.readString(fixture.module("app/hello.ts")).contains("\" two\""));
        assertEquals(Set.of(), edit.compiledClasses());
        assertEquals(classes.keySet(), classes(out).keySet());
        classes.forEach((name, bytes) -> assertEquals(-1, mismatch(bytes, out.resolve(name)), name));

        // nothing changed: nothing to do, the output untouched
        CompilationResult none = compiler.compile(fixture.request(Set.of(), Set.of()));
        assertEquals(CompilationResult.Status.NOTHING_TO_DO, none.status(), none.diagnostics().toString());

        // a new route changes the class of the controller, which is reported as changed
        fixture.writeHello("two", """
                @Get("/bye/{name}")
                bye(name: string): string {
                    return "Bye " + name;
                }
            """);
        CompilationResult route = compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of()));
        assertEquals(CompilationResult.Status.SUCCESS, route.status(), route.diagnostics().toString());
        assertTrue(route.compiledClasses().contains("app.HelloController"), route.compiledClasses().toString());
        assertFalse(route.compiledClasses().contains("app.Greeter"), route.compiledClasses().toString());
    }

    @Test
    void anEditCompilesTheSourcesItReachesAndNoOther() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        Path out = fixture.classOutput();
        Path counter = fixture.writeTypeScript("app/counter.ts", """
            import { Singleton } from "java:jakarta.inject";

            @Singleton
            export class Counter {
                next(from: number): number {
                    return from + 1;
                }
            }
            """);
        Path tally = fixture.writeTypeScript("app/tally.ts", """
            import { Singleton } from "java:jakarta.inject";
            import { Counter } from "./counter";

            @Singleton
            export class Tally {
                constructor(private readonly counter: Counter) {
                }

                twice(from: number): number {
                    return this.counter.next(this.counter.next(from));
                }
            }
            """);

        // nothing is kept of the sources yet: every source is compiled
        CompilationResult first = compiler.compile(fixture.request(Set.of(), Set.of()));
        assertEquals(CompilationResult.Status.SUCCESS, first.status(), first.diagnostics().toString());
        assertEquals(Set.of(fixture.hello(), counter, tally), first.compiledSources());

        // an edit of what a method does: its source alone, and its module alone
        Map<String, byte[]> before = files(out);
        fixture.writeTypeScript("app/counter.ts", Files.readString(counter).replace("return from + 1;", "return from + 2;"));
        CompilationResult body = compiler.compile(fixture.request(Set.of(counter), Set.of()));
        assertEquals(CompilationResult.Status.SUCCESS, body.status(), body.diagnostics().toString());
        assertEquals(Set.of(counter), body.compiledSources());
        assertEquals(Set.of(), body.compiledClasses());
        Map<String, byte[]> after = files(out);
        assertEquals(before.keySet(), after.keySet());
        assertEquals(List.of(TypeScriptFixture.MODULES + "app/counter.js"),
            before.keySet().stream().filter(name -> !java.util.Arrays.equals(before.get(name), after.get(name))).toList());

        // an edit of what a method takes: the source that imports it is compiled with it, and no other
        fixture.writeTypeScript("app/counter.ts", Files.readString(counter).replace("next(from: number): number {", "next(from: number, by: number = 2): number {"));
        CompilationResult signature = compiler.compile(fixture.request(Set.of(counter), Set.of()));
        assertEquals(CompilationResult.Status.SUCCESS, signature.status(), signature.diagnostics().toString());
        assertEquals(Set.of(counter, tally), signature.compiledSources());
        assertTrue(signature.compiledClasses().contains("app.Counter"), signature.compiledClasses().toString());
        assertFalse(signature.compiledClasses().contains("app.Greeter"), signature.compiledClasses().toString());

        // an edit of what a Java method does compiles no TypeScript source, and the TypeScript edit after it compiles
        // its source alone: the class path declares what it declared
        fixture.writeSalutation("text", "Good day");
        fixture.compileJava();
        CompilationResult java = compiler.compile(fixture.request(Set.of(), Set.of()));
        assertEquals(CompilationResult.Status.NOTHING_TO_DO, java.status(), java.diagnostics().toString());
        fixture.writeTypeScript("app/counter.ts", Files.readString(counter).replace("return from + 2;", "return from + by;"));
        CompilationResult afterJava = compiler.compile(fixture.request(Set.of(counter), Set.of()));
        assertEquals(CompilationResult.Status.SUCCESS, afterJava.status(), afterJava.diagnostics().toString());
        assertEquals(Set.of(counter), afterJava.compiledSources());

        // a source that is deleted takes what was written for it
        Files.delete(tally);
        CompilationResult deleted = compiler.compile(fixture.request(Set.of(), Set.of(tally)));
        assertEquals(CompilationResult.Status.SUCCESS, deleted.status(), deleted.diagnostics().toString());
        assertEquals(Set.of(), deleted.compiledSources());
        assertFalse(Files.exists(out.resolve("app/Tally.class")));
        assertFalse(Files.exists(out.resolve("app/$Tally$Definition.class")));
        assertTrue(Files.exists(out.resolve("app/Counter.class")));

        // another session goes on from what this one kept: an edit compiles its source, and a class output that
        // lost a file meanwhile is given it again
        compiler.close();
        Files.delete(out.resolve("app/Greeter.class"));
        fixture.writeTypeScript("app/counter.ts", Files.readString(counter).replace("return from + by;", "return from + by + 0;"));
        try (TypeScriptSourceCompiler next = new TypeScriptSourceCompiler()) {
            CompilationResult later = next.compile(fixture.request(Set.of(counter), Set.of()));
            assertEquals(CompilationResult.Status.SUCCESS, later.status(), later.diagnostics().toString());
            assertEquals(Set.of(counter), later.compiledSources());
            assertTrue(Files.exists(out.resolve("app/Greeter.class")));
            assertTrue(Files.readString(fixture.module("app/counter.ts")).contains("from + by + 0"));
        }
    }

    @Test
    void anEditTheTypeScriptCompilerRefusesFailsWithTheFileAndTheLineAndLeavesTheOutputAsItWas() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        Path out = fixture.classOutput();
        assertTrue(compiler.compile(fixture.request(Set.of(), Set.of()).asFull()).isSuccess());
        Map<String, byte[]> before = files(out);

        // line 8 returns a number where the method says a string
        fixture.writeTypeScript("app/hello.ts", Files.readString(fixture.hello()).replace("return Salutation.text() + \" \" + name + \" one\";", "return 1;"));
        CompilationResult broken = compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of()));

        assertEquals(CompilationResult.Status.FAILED, broken.status());
        CompileDiagnostic error = broken.errors().getFirst();
        assertEquals(fixture.hello().toRealPath(), Objects.requireNonNull(error.file()).toRealPath(), error.toString());
        assertEquals(8, error.line(), error.toString());
        assertTrue(error.column() > 0, error.toString());
        assertTrue(error.message().contains("TS2322"), error.toString());
        assertSameFiles(before, out);

        fixture.writeHello("three");
        CompilationResult fixed = compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of()));
        assertEquals(CompilationResult.Status.SUCCESS, fixed.status(), fixed.diagnostics().toString());
        assertTrue(Files.readString(fixture.module("app/hello.ts")).contains("\" three\""));
    }

    @Test
    void anEditAProcessorRefusesFailsWithTheFileAndTheLineAndLeavesTheOutputAsItWas() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        Path out = fixture.classOutput();
        assertTrue(compiler.compile(fixture.request(Set.of(), Set.of()).asFull()).isSuccess());
        Map<String, byte[]> before = files(out);

        // the TypeScript compiler accepts the value of the decorator, which the build cannot read: it is no literal
        fixture.writeTypeScript("app/hello.ts", Files.readString(fixture.hello()).replace("@Controller(\"/hello\")", "@Controller(\"/hel\" + PATH)")
            + "\nconst PATH = \"lo\";\n");
        CompilationResult broken = compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of()));

        assertEquals(CompilationResult.Status.FAILED, broken.status());
        CompileDiagnostic error = broken.errors().getFirst();
        assertNotNull(error.file(), error.toString());
        assertEquals(fixture.hello().toRealPath(), error.file().toRealPath(), error.toString());
        assertEquals(12, error.line(), error.toString());
        assertSameFiles(before, out);
    }

    @Test
    void whatCouldNotBeCopiedToTheOutputIsCopiedByTheNextCompilation() throws Exception {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        assertTrue(compiler.compile(fixture.request(Set.of(), Set.of()).asFull()).isSuccess());
        Path module = fixture.module("app/hello.ts");
        Path directory = module.getParent();
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(directory);

        // the sources compile, and the module cannot be put where the application reads it
        fixture.writeHello("three");
        CompilationResult failed;
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            failed = compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of()));
        } finally {
            Files.setPosixFilePermissions(directory, permissions);
        }
        assertEquals(CompilationResult.Status.FAILED, failed.status());
        assertFalse(Files.readString(module).contains("\" three\""));

        // the next compilation has nothing to compile, and the output is given what the last one compiled
        CompilationResult next = compiler.compile(fixture.request(Set.of(), Set.of()));
        assertEquals(CompilationResult.Status.SUCCESS, next.status(), next.diagnostics().toString());
        assertTrue(Files.readString(module).contains("\" three\""));
    }

    @Test
    void theOutputIsComparedInFullUntilACompilationOfTheSessionSucceeded() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        Path out = fixture.classOutput();
        assertTrue(compiler.compile(fixture.request(Set.of(), Set.of()).asFull()).isSuccess());
        Map<String, byte[]> before = classes(out);
        String lost = before.keySet().iterator().next();

        // another session finds an output that is not what the last one left, and its first compilation fails
        TypeScriptSourceCompiler second = new TypeScriptSourceCompiler();
        try {
            Files.delete(out.resolve(lost));
            String hello = Files.readString(fixture.hello());
            fixture.writeTypeScript("app/hello.ts", hello.replace("return Salutation.text() + \" \" + name + \" one\";", "return 1;"));
            assertEquals(CompilationResult.Status.FAILED, second.compile(fixture.request(Set.of(fixture.hello()), Set.of())).status());

            // the one that succeeds makes all of the output what the sources compile to
            fixture.writeHello("three");
            CompilationResult fixed = second.compile(fixture.request(Set.of(fixture.hello()), Set.of()));
            assertEquals(CompilationResult.Status.SUCCESS, fixed.status(), fixed.diagnostics().toString());
            assertTrue(Files.exists(out.resolve(lost)), lost);
            assertEquals(before.keySet(), classes(out).keySet());
        } finally {
            second.close();
        }
    }

    @Test
    void aDeletedSourceTakesItsOutputsWithIt() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        Path out = fixture.classOutput();
        Path other = fixture.writeTypeScript("app/farewell.ts", """
            import { Singleton } from "java:jakarta.inject";

            @Singleton
            export class Farewell {
                bye(): string {
                    return "Bye";
                }
            }
            """);
        assertTrue(compiler.compile(fixture.request(Set.of(), Set.of()).asFull()).isSuccess());
        assertTrue(Files.exists(out.resolve("app/Farewell.class")));
        assertTrue(Files.exists(out.resolve("app/$Farewell$Definition.class")));
        assertTrue(Files.exists(fixture.module("app/farewell.ts")));

        Files.delete(other);
        CompilationResult deleted = compiler.compile(fixture.request(Set.of(), Set.of(other)));

        assertEquals(CompilationResult.Status.SUCCESS, deleted.status(), deleted.diagnostics().toString());
        assertFalse(Files.exists(out.resolve("app/Farewell.class")));
        assertFalse(Files.exists(out.resolve("app/$Farewell$Definition.class")));
        assertFalse(Files.exists(fixture.module("app/farewell.ts")));
        assertTrue(deleted.removedOutputs().contains(out.resolve("app/Farewell.class")), deleted.removedOutputs().toString());
        assertTrue(deleted.compiledClasses().contains("app.Farewell"), deleted.compiledClasses().toString());
        assertTrue(Files.exists(out.resolve("app/Greeter.class")));
        try (Stream<Path> files = Files.walk(out)) {
            assertTrue(files.noneMatch(file -> file.getFileName().toString().contains("Farewell")));
        }
    }

    @Test
    void aChangeOfWhatAJavaClassDeclaresCompilesTheSourcesAgainAndOneOfAMethodBodyDoesNot() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        assertTrue(compiler.compile(fixture.request(Set.of(), Set.of()).asFull()).isSuccess());

        // the request that follows a compilation of the Java sources names the classes that changed, and no source
        CompilationResult unchanged = compiler.compile(fixture.request(Set.of(), Set.of()).withAffectedClasses(Set.of("base.Salutation")));
        assertEquals(CompilationResult.Status.NOTHING_TO_DO, unchanged.status(), unchanged.diagnostics().toString());
        assertEquals(Set.of(), unchanged.compiledSources());

        // nor does a change of the body of a Java method compile them: the sources read what a class declares
        fixture.writeSalutation("text", "Hi");
        fixture.compileJava();
        CompilationResult body = compiler.compile(fixture.request(Set.of(), Set.of()).withAffectedClasses(Set.of("base.Salutation")));
        assertEquals(CompilationResult.Status.NOTHING_TO_DO, body.status(), body.diagnostics().toString());
        assertEquals(Set.of(), body.compiledSources());

        // the method the TypeScript source calls is gone: the source no longer compiles, and says where
        fixture.writeSalutation("words", "Hello");
        fixture.compileJava();
        CompilationResult broken = compiler.compile(fixture.request(Set.of(), Set.of()).withAffectedClasses(Set.of("base.Salutation")));
        assertEquals(CompilationResult.Status.FAILED, broken.status());
        CompileDiagnostic error = broken.errors().getFirst();
        assertEquals(fixture.hello().toRealPath(), Objects.requireNonNull(error.file()).toRealPath(), error.toString());
        assertEquals(8, error.line(), error.toString());
        assertTrue(error.message().contains("'text'"), error.toString());

        // the source follows the class
        fixture.writeTypeScript("app/hello.ts", Files.readString(fixture.hello()).replace("Salutation.text()", "Salutation.words()"));
        CompilationResult again = compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of()));
        assertEquals(CompilationResult.Status.SUCCESS, again.status(), again.diagnostics().toString());
        assertEquals(Set.of(fixture.hello()), again.compiledSources());
        assertTrue(Files.readString(fixture.module("app/hello.ts")).contains("Salutation.words()"));
    }

    @Test
    void aTestFileWrittenAgainstVitestIsLeftOutWithAWarningWhereNoNpmPackagesAreNamed() throws Exception {
        // the build of this repository names one for every test: this application has none
        String named = System.clearProperty("micronaut.typescript.node-modules");
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        fixture.writeTypeScript("app/hello.test.ts", """
            import { expect, test } from "vitest";

            test("adds", () => {
                expect(1 + 1).toBe(2);
            });
            """);

        CompilationResult compiled;
        try {
            compiled = compiler.compile(fixture.request(Set.of(), Set.of()).asFull());
        } finally {
            if (named != null) {
                System.setProperty("micronaut.typescript.node-modules", named);
            }
        }

        assertEquals(CompilationResult.Status.SUCCESS, compiled.status(), compiled.diagnostics().toString());
        assertEquals(List.of(), compiled.errors());
        CompileDiagnostic warning = compiled.diagnostics().getFirst();
        assertEquals(CompileDiagnostic.Severity.WARNING, warning.severity());
        assertTrue(warning.message().contains("app/hello.test.ts"), warning.toString());
        assertFalse(Files.exists(fixture.module("app/hello.test.ts")));
        assertTrue(Files.exists(fixture.module("app/hello.ts")));
    }

    @Test
    void aTestFileIsLeftOutWithAWarningWhereTheTestsAreSaidToBeElsewhere() throws Exception {
        assumeTrue(System.getProperty("micronaut.typescript.node-modules") != null, "no npm packages are named");
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        Path test = fixture.writeTypeScript("app/hello.test.ts", """
            import { expect, test } from "vitest";

            test("adds", () => {
                expect(1 + 1).toBe(2);
            });
            """);
        // compiled with the sources it is among, as a build that has one source set compiles it
        assertTrue(compiler.compile(fixture.request(Set.of(), Set.of()).asFull()).isSuccess());
        assertTrue(Files.exists(fixture.module("app/hello.test.ts")));

        Path tests = project.resolve("test");
        CompilationResult left = compiler.compile(fixture.request(Set.of(), Set.of(), "--tests-in", tests.toString()));

        assertEquals(CompilationResult.Status.SUCCESS, left.status(), left.diagnostics().toString());
        assertEquals(List.of(), left.errors());
        CompileDiagnostic warning = left.diagnostics().getFirst();
        assertEquals(CompileDiagnostic.Severity.WARNING, warning.severity());
        assertTrue(warning.message().contains(test.toString()) && warning.message().contains(tests.toString()), warning.toString());
        assertFalse(Files.exists(fixture.module("app/hello.test.ts")));
        assertTrue(Files.exists(fixture.module("app/hello.ts")));

        // an edit of it changes nothing of the application, and is not answered with the warning again
        Files.writeString(test, Files.readString(test).replace("toBe(2)", "toBe(3)"));
        CompilationResult edited = compiler.compile(fixture.request(Set.of(test), Set.of(), "--tests-in", tests.toString()));
        assertEquals(CompilationResult.Status.NOTHING_TO_DO, edited.status(), edited.diagnostics().toString());
        assertEquals(List.of(), edited.diagnostics());
    }

    @Test
    void theDeclarationsOfTheJavaApiAreWrittenAgainWhenASourceImportsMoreOfIt() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        assertTrue(compiler.compile(fixture.request(Set.of(), Set.of()).asFull()).isSuccess());

        // a type of the JDK is declared for the sources that import it, and no compilation before this one did
        Path counter = fixture.writeTypeScript("app/counter.ts", """
            import { Singleton } from "java:jakarta.inject";
            import { AtomicInteger } from "java:java.util.concurrent.atomic";

            @Singleton
            export class Counter {
                next(): number {
                    return new AtomicInteger(41).incrementAndGet();
                }
            }
            """);
        CompilationResult imported = compiler.compile(fixture.request(Set.of(counter), Set.of()));

        assertEquals(CompilationResult.Status.SUCCESS, imported.status(), imported.diagnostics().toString());
        assertTrue(Files.exists(fixture.classOutput().resolve("app/Counter.class")));
    }

    @Test
    void oneProcessOfTheTypeScriptCompilerServesTheCompilationsOfASession() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        assertTrue(compiler.compile(fixture.request(Set.of(), Set.of()).asFull()).isSuccess());
        List<Long> first = compilerProcesses();
        assertEquals(1, first.size(), first.toString());

        fixture.writeHello("two");
        assertTrue(compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of())).isSuccess());
        fixture.writeTypeScript("app/hello.ts", "export const broken: string = 1;\n");
        assertFalse(compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of())).isSuccess());
        fixture.writeHello("three");
        assertTrue(compiler.compile(fixture.request(Set.of(fixture.hello()), Set.of())).isSuccess());
        assertEquals(first, compilerProcesses());

        compiler.close();
        assertEquals(List.of(), compilerProcesses());
    }

    @Test
    void aCompilationWithoutACompilerSaysHowOneIsNamed() throws Exception {
        assumeTrue(System.getenv("MICRONAUT_TYPESCRIPT_TSC") == null, "the environment names a compiler");
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        String tsc = System.getProperty("micronaut.typescript.tsc");
        System.clearProperty("micronaut.typescript.tsc");
        try {
            CompilationResult unnamed = compiler.compile(fixture.request(Set.of(), Set.of()).asFull());
            assertEquals(CompilationResult.Status.FAILED, unnamed.status());
            String message = unnamed.errors().getFirst().message();
            assertTrue(message.contains("micronaut.typescript.tsc") && message.contains("MICRONAUT_TYPESCRIPT_TSC") && message.contains("--tsc"), message);
            assertFalse(Files.exists(fixture.classOutput()));

            // the options of the language name it as the arguments of the build's tool do
            CompilationResult named = compiler.compile(fixture.request(Set.of(), Set.of(), "--tsc", tsc).asFull());
            assertEquals(CompilationResult.Status.SUCCESS, named.status(), named.diagnostics().toString());
        } finally {
            System.setProperty("micronaut.typescript.tsc", tsc);
        }

        CompilationResult missing = compiler.compile(fixture.request(Set.of(), Set.of(), "--tsc", project.resolve("no-such-tsc").toString()).asFull());
        assertEquals(CompilationResult.Status.FAILED, missing.status());
        assertTrue(missing.errors().getFirst().message().contains("no-such-tsc"), missing.errors().toString());
    }

    @Test
    void aClassOutputAnotherLanguageWritesToIsRefused() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        fixture.compileJava();
        TypeScriptFixture shared = new TypeScriptFixture(fixture.project(), fixture.typescript(), fixture.java(), fixture.javaOutput(), fixture.javaOutput());

        CompilationResult refused = compiler.compile(shared.request(Set.of(), Set.of()).asFull());

        assertEquals(CompilationResult.Status.FAILED, refused.status());
        assertTrue(refused.errors().getFirst().message().contains("micronaut.dev.compile.typescript.output"), refused.errors().toString());
        assertTrue(Files.exists(fixture.javaOutput().resolve("base/Salutation.class")));
        assertFalse(Files.exists(fixture.javaOutput().resolve("app/Greeter.class")));
    }

    // The processes of the TypeScript compiler this JVM started
    private static List<Long> compilerProcesses() throws IOException {
        Path tsc = Path.of(System.getProperty("micronaut.typescript.tsc")).toRealPath();
        return ProcessHandle.current().children()
            .filter(process -> process.isAlive() && process.info().command().map(command -> isSameFile(Path.of(command), tsc)).orElse(false))
            .map(ProcessHandle::pid).sorted().toList();
    }

    private static boolean isSameFile(Path command, Path tsc) {
        try {
            return Files.isSameFile(command, tsc);
        } catch (IOException e) {
            return false;
        }
    }

    private static Map<String, byte[]> classes(Path directory) throws IOException {
        Map<String, byte[]> classes = files(directory);
        classes.keySet().removeIf(name -> !name.endsWith(".class"));
        return classes;
    }

    private static Map<String, byte[]> files(Path directory) throws IOException {
        Map<String, byte[]> contents = new TreeMap<>();
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                contents.put(directory.relativize(file).toString(), Files.readAllBytes(file));
            }
        }
        return contents;
    }

    private static void assertSameFiles(Map<String, byte[]> before, Path directory) throws IOException {
        assertEquals(before.keySet(), files(directory).keySet());
        before.forEach((name, bytes) -> assertEquals(-1, mismatch(bytes, directory.resolve(name)), name));
    }

    private static long mismatch(byte[] expected, Path file) {
        try {
            return java.util.Arrays.mismatch(expected, Files.readAllBytes(file));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
