package io.micronaut.dev.typescript;

import io.micronaut.dev.DevRuntime;
import io.micronaut.dev.MicronautDevMain;
import io.micronaut.dev.compile.CompilationRequest;
import io.micronaut.dev.compile.SourceKind;
import io.micronaut.dev.compile.SourceRoot;
import io.micronaut.dev.manifest.DevManifest;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * An application written in TypeScript beside a Java source it calls: {@code app/hello.ts} declares a bean and a
 * controller that answers with what the bean says, which starts with what the Java {@code base.Salutation} says.
 * The Java classes and the TypeScript ones each have a class output.
 */
record TypeScriptFixture(Path project, Path typescript, Path java, Path classOutput, Path javaOutput) {

    static final String MODULES = "META-INF/micronaut/typescript/modules/";

    static TypeScriptFixture create(Path project) throws IOException {
        TypeScriptFixture fixture = new TypeScriptFixture(project,
            Files.createDirectories(project.resolve("src/main/typescript")),
            Files.createDirectories(project.resolve("src/main/java")),
            project.resolve("build/classes/typescript"),
            project.resolve("build/classes/java"));
        fixture.writeSalutation("text", "Hello");
        fixture.writeHello("one");
        return fixture;
    }

    Path hello() {
        return typescript.resolve("app/hello.ts");
    }

    Path salutation() {
        return java.resolve("base/Salutation.java");
    }

    /**
     * @param suffix What the bean ends its greeting with
     */
    void writeHello(String suffix) throws IOException {
        writeHello(suffix, "");
    }

    /**
     * @param suffix What the bean ends its greeting with
     * @param routes More methods of the controller
     */
    void writeHello(String suffix, String routes) throws IOException {
        writeTypeScript("app/hello.ts", """
            import { Controller, Get } from "java:io.micronaut.http.annotation";
            import { Singleton } from "java:jakarta.inject";
            import { Salutation } from "java:base";

            @Singleton
            export class Greeter {
                greet(name: string): string {
                    return Salutation.text() + " " + name + " %s";
                }
            }

            @Controller("/hello")
            export class HelloController {
                constructor(private readonly greeter: Greeter) {
                }

                @Get("/{name}")
                hello(name: string): string {
                    return this.greeter.greet(name);
                }
            %s}
            """.formatted(suffix, routes));
    }

    /**
     * @param method The name of the static method that gives the salutation
     * @param salutation What it gives
     */
    void writeSalutation(String method, String salutation) throws IOException {
        Files.createDirectories(salutation().getParent());
        Files.writeString(salutation(), """
            package base;

            public final class Salutation {
                private Salutation() {
                }

                public static String %s() {
                    return "%s";
                }
            }
            """.formatted(method, salutation));
    }

    Path writeTypeScript(String relative, String source) throws IOException {
        Path file = typescript.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        return file;
    }

    /**
     * @param relative The path of a source below the source directory, as {@code app/hello.ts}
     * @return The JavaScript the compiler emitted for it, in the class output
     */
    Path module(String relative) {
        return classOutput.resolve(MODULES + relative.substring(0, relative.length() - ".ts".length()) + ".js");
    }

    static List<Path> testClasspath() {
        return Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator)).map(Path::of).toList();
    }

    /**
     * Compiles the Java source with the Java compiler of the JDK, as the Java compiler of development mode does
     * before the TypeScript sources are compiled.
     */
    void compileJava() throws IOException {
        Files.createDirectories(javaOutput);
        int result = javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", javaOutput.toString(), salutation().toString());
        if (result != 0) {
            throw new IllegalStateException("The Java source of the fixture did not compile");
        }
    }

    /**
     * Starts the application in development mode from a manifest as a build plugin writes it: the sources of both
     * languages, a class output for each, both reloadable, and the server on a port of its own.
     *
     * @return The development runtime, with the first generation running
     */
    DevRuntime launch() throws IOException {
        return launch("");
    }

    /**
     * Starts the application in development mode, with more entries of the manifest.
     *
     * @param entries Lines of the manifest, as {@code micronaut.dev.patch-in-place=false}
     * @return The development runtime, with the first generation running
     */
    DevRuntime launch(String entries) throws IOException {
        Files.write(project.resolve("cp.argfile"), testClasspath().stream().map(Path::toString).toList());
        Path manifest = project.resolve("dev.properties");
        Files.writeString(manifest, """
            micronaut.dev.main-class=io.micronaut.context.typescript.TypeScriptApplication
            micronaut.dev.reloadable=build/classes/typescript,build/classes/java
            micronaut.dev.compile-classpath=@cp.argfile
            micronaut.dev.processor-path=@cp.argfile
            micronaut.dev.sources.typescript=src/main/typescript
            micronaut.dev.sources.java=src/main/java
            micronaut.dev.compile.typescript.output=build/classes/typescript
            micronaut.dev.compile.java.output=build/classes/java
            """ + entries);
        return new MicronautDevMain().launch(DevManifest.load(manifest), new String[] {"-micronaut.server.port=-1"});
    }

    /**
     * @return A request for the TypeScript sources, compiled against the test classpath and the Java classes
     */
    CompilationRequest request(Set<Path> changed, Set<Path> deleted, String... options) {
        List<Path> classpath = new ArrayList<>(testClasspath());
        classpath.add(javaOutput);
        return new CompilationRequest(SourceKind.TYPESCRIPT, List.of(new SourceRoot(SourceKind.TYPESCRIPT, typescript)), changed, deleted, false, classpath, List.of(),
            classOutput, project.resolve("build/generated"), List.of(options));
    }
}
