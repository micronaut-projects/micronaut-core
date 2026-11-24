package io.micronaut.dev.typescript;

import io.micronaut.context.ApplicationContext;
import io.micronaut.dev.CompileFailure;
import io.micronaut.dev.DevRuntime;
import io.micronaut.dev.compile.CompileDiagnostic;
import io.micronaut.dev.compile.SourceKind;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An application written in TypeScript in development mode, with the settings a manifest has unless it says
 * otherwise: an edit is compiled as the watcher reports it, and what it changed is served by a new generation.
 */
class TypeScriptReloadTest {

    private static final Duration START = Duration.ofMinutes(2);

    @TempDir
    Path project;

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void anApplicationRunsFromACleanCheckoutAndItsEditsAreServed() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        DevRuntime runtime = fixture.launch();
        try {
            // compiled from a clean checkout: the Java source, then the TypeScript sources against its class
            ApplicationContext first = runtime.context().orElseThrow();
            assertEquals(1, runtime.generation());
            assertEquals("Hello Ada one", get(first, "/hello/Ada").body());
            assertEquals(404, get(first, "/hello/bye/Ada").statusCode());

            // an edit of the body of a bean's method changes the module and no class: the running application is
            // given the method, and nothing restarts
            fixture.writeHello("two");
            runtime.changed(List.of(fixture.hello()), List.of());
            assertTrue(runtime.lastFailure().isEmpty());
            assertEquals(1, runtime.generation());
            assertTrue(first.isRunning());
            assertEquals("Hello Ada two", get(first, "/hello/Ada").body());
            // and once more, from what the first patch left
            fixture.writeHello("two and a half");
            runtime.changed(List.of(fixture.hello()), List.of());
            assertEquals(1, runtime.generation());
            assertEquals("Hello Ada two and a half", get(first, "/hello/Ada").body());
            fixture.writeHello("two");
            runtime.changed(List.of(fixture.hello()), List.of());
            assertEquals("Hello Ada two", greet(first));
            ApplicationContext second = first;

            // an edit that does not compile: the generation keeps running, and the failure names the file and the line
            fixture.writeTypeScript("app/hello.ts", Files.readString(fixture.hello()).replace("return this.greeter.greet(name);", "return this.greeter.great(name);"));
            runtime.changed(List.of(fixture.hello()), List.of());
            CompileFailure failure = runtime.lastFailure().orElseThrow();
            assertEquals(SourceKind.TYPESCRIPT, failure.kind());
            CompileDiagnostic error = failure.errors().getFirst();
            assertEquals(fixture.hello().toRealPath(), Objects.requireNonNull(error.file()).toRealPath(), error.toString());
            assertEquals(19, error.line(), error.toString());
            assertTrue(error.message().contains("'great'"), error.toString());
            assertEquals(1, runtime.generation());
            assertTrue(second.isRunning());
            assertEquals("Hello Ada two", greet(second));
            // a request is answered with the failure until the sources compile again, as for every language
            HttpResponse<String> unavailable = get(second, "/hello/Ada");
            assertEquals(503, unavailable.statusCode());
            assertTrue(unavailable.body().contains("\"kind\":\"typescript\""), unavailable.body());

            // the fix, with a new route
            fixture.writeHello("three", """
                    @Get("/bye/{name}")
                    bye(name: string): string {
                        return "Bye " + name;
                    }
                """);
            runtime.changed(List.of(fixture.hello()), List.of());
            ApplicationContext third = runtime.awaitGeneration(2, START);
            assertTrue(runtime.lastFailure().isEmpty());
            assertEquals("Hello Ada three", get(third, "/hello/Ada").body());
            assertEquals("Bye Ada", get(third, "/hello/bye/Ada").body());

            // a new source with a bean and a controller of its own
            Path farewell = fixture.writeTypeScript("app/farewell.ts", """
                import { Controller, Get } from "java:io.micronaut.http.annotation";
                import { Singleton } from "java:jakarta.inject";

                @Singleton
                export class Farewell {
                    words(): string {
                        return "So long";
                    }
                }

                @Controller("/farewell")
                export class FarewellController {
                    constructor(private readonly farewell: Farewell) {
                    }

                    @Get
                    say(): string {
                        return this.farewell.words();
                    }
                }
                """);
            runtime.changed(List.of(farewell), List.of());
            ApplicationContext fourth = runtime.awaitGeneration(3, START);
            assertEquals("So long", get(fourth, "/farewell").body());
            assertTrue(fourth.containsBean(fourth.getClassLoader().loadClass("app.Farewell")));

            // the source is deleted: its beans and its route are gone, and the rest is served
            Files.delete(farewell);
            runtime.changed(List.of(), List.of(farewell));
            ApplicationContext fifth = runtime.awaitGeneration(4, START);
            assertEquals(404, get(fifth, "/farewell").statusCode());
            assertThrows(ClassNotFoundException.class, () -> fifth.getClassLoader().loadClass("app.Farewell"));
            assertEquals("Hello Ada three", get(fifth, "/hello/Ada").body());

            // an edit of the Java class the TypeScript calls
            fixture.writeSalutation("text", "Hi");
            runtime.changed(List.of(fixture.salutation()), List.of());
            ApplicationContext sixth = runtime.awaitGeneration(5, START);
            assertEquals("Hi Ada three", get(sixth, "/hello/Ada").body());

            // a Java edit that takes away what the TypeScript calls: the TypeScript sources are compiled against the
            // new class and fail, and the generation keeps serving
            fixture.writeSalutation("words", "Hey");
            runtime.changed(List.of(fixture.salutation()), List.of());
            CompileFailure java = runtime.lastFailure().orElseThrow();
            assertEquals(SourceKind.TYPESCRIPT, java.kind());
            assertEquals(fixture.hello().toRealPath(), Objects.requireNonNull(java.errors().getFirst().file()).toRealPath(), java.errors().toString());
            assertEquals(5, runtime.generation());
            assertEquals("Hi Ada three", greet(sixth));

            // the TypeScript follows the Java class
            fixture.writeTypeScript("app/hello.ts", Files.readString(fixture.hello()).replace("Salutation.text()", "Salutation.words()"));
            runtime.changed(List.of(fixture.hello()), List.of());
            ApplicationContext seventh = runtime.awaitGeneration(6, START);
            assertTrue(runtime.lastFailure().isEmpty());
            assertEquals("Hey Ada three", get(seventh, "/hello/Ada").body());
        } finally {
            runtime.close();
        }
    }

    @Test
    void aPatchKeepsWhatTheBeansHoldAndAnEditOfMoreThanAMethodRestarts() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        Path counter = fixture.writeTypeScript("app/counter.ts", """
            import { Controller, Get } from "java:io.micronaut.http.annotation";
            import { Singleton } from "java:jakarta.inject";

            const unit = "hits";

            function report(count: number): string {
                return count + " " + unit;
            }

            @Singleton
            export class Counter {
                private count = 0;
                private readonly step = 1;

                next(): string {
                    this.count += this.step;
                    return report(this.count);
                }
            }

            @Controller("/count")
            export class CounterController {
                constructor(private readonly counter: Counter) {
                }

                @Get
                next(): string {
                    return this.counter.next();
                }
            }
            """);
        DevRuntime runtime = fixture.launch();
        try {
            ApplicationContext first = runtime.context().orElseThrow();
            String one = get(first, "/count").body();
            assertTrue(one.endsWith(" hits"), one);

            // what a method and a function of the module do: the objects of the bean go on counting
            fixture.writeTypeScript("app/counter.ts", Files.readString(counter)
                .replace("return count + \" \" + unit;", "return count + \" \" + unit + \" so far\";")
                .replace("this.count += this.step;", "this.count += this.step * 100;"));
            runtime.changed(List.of(counter), List.of());
            assertTrue(runtime.lastFailure().isEmpty());
            assertEquals(1, runtime.generation());
            int served = 0;
            for (int i = 0; i < 16 && served == 0; i++) {
                // each event loop has an object of the bean: the one that counted before is at 101 or more
                String next = get(first, "/count").body();
                assertTrue(next.endsWith(" hits so far"), next);
                int count = Integer.parseInt(next.substring(0, next.indexOf(' ')));
                served = count % 100 != 0 ? count : 0;
            }
            assertTrue(served > 100, "no object of the bean kept its count");

            // the value a field starts with: the objects that exist were created with the old one, so a new generation
            fixture.writeTypeScript("app/counter.ts", Files.readString(counter).replace("private readonly step = 1;", "private readonly step = 5;"));
            runtime.changed(List.of(counter), List.of());
            ApplicationContext second = runtime.awaitGeneration(2, START);
            assertEquals("500 hits so far", get(second, "/count").body().replaceFirst("^\\d+", "500"));
            String restarted = get(second, "/count").body();
            assertEquals(0, Integer.parseInt(restarted.substring(0, restarted.indexOf(' '))) % 500, restarted);

            // what the module holds outside its classes and functions
            fixture.writeTypeScript("app/counter.ts", Files.readString(counter).replace("const unit = \"hits\";", "const unit = \"calls\";"));
            runtime.changed(List.of(counter), List.of());
            ApplicationContext third = runtime.awaitGeneration(3, START);
            assertTrue(get(third, "/count").body().endsWith(" calls so far"));
        } finally {
            runtime.close();
        }
    }

    // Calls the bean through its Java type, as Java code of the application would
    private static String greet(ApplicationContext context) throws Exception {
        Class<?> type = context.getClassLoader().loadClass("app.Greeter");
        return (String) type.getMethod("greet", String.class).invoke(context.getBean(type), "Ada");
    }

    private HttpResponse<String> get(ApplicationContext context, String path) throws Exception {
        int port = context.getBean(EmbeddedServer.class).getPort();
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
