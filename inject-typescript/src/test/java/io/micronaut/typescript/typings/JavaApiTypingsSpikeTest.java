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
package io.micronaut.typescript.typings;

import io.micronaut.json.tree.JsonNode;
import io.micronaut.typescript.compiler.api.TscApiClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 0, spike S3 of the TypeScript feasibility study: can declarations for the Java API be generated accurately
 * enough for the compiler and the editor? The declarations are generated for the Micronaut HTTP class path of this
 * test and checked by the TypeScript compiler named by {@code micronaut.typescript.tsc}.
 */
public class JavaApiTypingsSpikeTest {

    private static final Predicate<String> PACKAGES = name -> name.startsWith("io.micronaut") || name.startsWith("jakarta.inject");
    private static final Pattern DIAGNOSTIC = Pattern.compile("^(.+?)\\((\\d+),(\\d+)\\): error (TS\\d+): (.*)$");

    /** The project configuration the tool would generate. */
    public static final String TSCONFIG = """
        {
          "compilerOptions": {
            "target": "es2023",
            "module": "esnext",
            "moduleResolution": "bundler",
            "strict": true,
            "experimentalDecorators": true,
            "noEmit": true,
            "types": []
          },
          "include": ["src", ".micronaut/types"]
        }
        """;

    /** An application written against the generated declarations. */
    public static final String BOOKS = """
        import { Singleton, Named } from "java:jakarta.inject";
        import { Controller, Get, Header, PathVariable } from "java:io.micronaut.http.annotation";
        import { HttpRequest, HttpResponse, HttpStatus, MutableHttpResponse } from "java:io.micronaut.http";
        import type { int } from "micronaut";

        export interface Book {
            title: string;
            pages: int;
        }

        @Singleton
        export class BookService {
            constructor(@Named("audit") private readonly audit: string[]) {}

            find(id: int): Book | null {
                this.audit.push(`find ${id}`);
                return id === 7 ? { title: "Dune", pages: 612 } : null;
            }
        }

        @Controller("/books")
        export class BookController {
            constructor(private readonly service: BookService) {}

            @Get("/{id}")
            show(@PathVariable id: int): MutableHttpResponse<Book> {
                const book = this.service.find(id);
                return book ? HttpResponse.ok(book) : HttpResponse.notFound();
            }

            @Get({ value: "/status", produces: ["text/plain"] })
            status(@Header("X-Trace") trace: string, request: HttpRequest<any>): string {
                const status: HttpStatus = HttpStatus.OK;
                return trace + request.getPath() + " " + status.getCode() + " " + status.name();
            }
        }
        """;

    /** Each line is a mistake the declarations must let the compiler catch. */
    private static final String MISTAKES = """
        import { Controller } from "java:io.micronaut.http.annotation";
        import { HttpResponse, HttpStatus } from "java:io.micronaut.http";

        @Controller(42)
        export class Wrong {
            a() { return HttpResponse.ok("x").statuss(404); }
            b(): string { return HttpStatus.OK.getCode(); }
            c() { return HttpResponse.created(); }
            d() { return HttpResponse.ok("x").headers(headers => { headers.add("X-A", "1"); }); } // accepted: headers takes a Consumer
        }
        """;

    @Test
    void generatesDeclarationsForTheHttpClassPath() throws IOException {
        Generated generated = generate();
        JavaApiTypings.Result result = generated.result();
        System.out.printf("typings: %d packages, %d types, %d members, %d KB in %d ms (documentation read in %d ms, second generation %d ms)%n",
            result.packageCount(), result.typeCount(), result.memberCount(), result.size() >> 10, generated.millis(), generated.documentationMillis(), generated.secondMillis());

        String http = result.files().get("java/io.micronaut.http.d.ts");
        assertTrue(http.startsWith("// Generated"), http.substring(0, 80));
        assertTrue(http.contains("declare module \"java:io.micronaut.http\" {"));
        // an interface with static factories and a type parameter
        assertTrue(http.contains("export abstract class HttpResponse<B = any> {"), "HttpResponse is declared");
        assertTrue(http.contains("static ok<T = any>(body: T): MutableHttpResponse<T>;"), "a generic static method keeps its type parameter and parameter name");
        // an enum
        assertTrue(http.contains("static readonly NOT_FOUND: HttpStatus;"));
        // a JDK type at the boundary
        assertTrue(http.contains("getContentType(): JavaOptional<MediaType>;"));
        // documentation
        assertTrue(Pattern.compile("/\\*\\* [^\\n]*Common interface for HTTP response[^\\n]* \\*/\\n\\s+export abstract class HttpResponse").matcher(http).find(), "the type's Javadoc is carried over");
        // each overload has its own (BL27)
        assertTrue(Pattern.compile("/\\*\\*(?: |\\n\\s+\\* )Return an io.micronaut.http.HttpStatus#OK response with an empty body.(?: \\*/|\\n(?:\\s+\\* .*\\n)*\\s+\\*/)\\n\\s+static ok<T = any>\\(\\): ").matcher(http).find(), "ok() has its Javadoc");
        assertTrue(Pattern.compile("/\\*\\*(?: |\\n\\s+\\* )Return an io.micronaut.http.HttpStatus#OK response with a body.(?: \\*/|\\n(?:\\s+\\* .*\\n)*\\s+\\*/)\\n\\s+static ok<T = any>\\(body: T\\): ").matcher(http).find(), "ok(body) has its Javadoc");

        // a functional interface also takes a function
        System.out.println("function types, for example: " + http.lines().filter(line -> line.contains("=>")).map(String::strip).limit(4).toList());
        assertTrue(http.contains("=>"), "functional interfaces are declared as functions");
        // beside an overload that takes a map too, which the run time gives an object or a Map: headers(Consumer) comes
        // before headers(Map), so that the compiler gives an arrow function its parameter types (BL100)
        System.out.printf("overloads left out: %d %s%n", result.overloadsLeftOut().size(), result.overloadsLeftOut().stream().limit(6).toList());
        System.out.printf("overloads declared without their function: %d %s%n", result.overloadsNarrowed().size(), result.overloadsNarrowed().stream().limit(6).toList());
        assertTrue(result.overloadsLeftOut().stream().noneMatch(overload -> overload.startsWith("io.micronaut.http.MutableHttpResponse.headers(Consumer")), result.overloadsLeftOut().toString());
        List<String> headers = http.lines().map(String::strip).filter(line -> line.startsWith("headers(")).toList();
        assertTrue(headers.size() >= 2 && headers.get(0).contains("=>") && headers.get(1).contains("ReadonlyMap"), headers.toString());

        String annotations = result.files().get("java/io.micronaut.http.annotation.d.ts");
        assertTrue(annotations.contains("export function Controller(value: string): JavaClassDecorator;"), annotations.lines().filter(l -> l.contains("function Controller")).toList().toString());
        assertTrue(annotations.contains("export function PathVariable(members?: {"));
        String inject = result.files().get("java/jakarta.inject.d.ts");
        // both forms: called, and applied as it is to a class, a method, a field or a parameter
        assertTrue(inject.contains("export function Singleton(): "), inject);
        assertTrue(inject.contains("export function Singleton<T extends JavaDecoratorTarget>(target: T): void;"), inject);
        assertTrue(annotations.contains("export function PathVariable(target: object, propertyKey: string | symbol | undefined, parameterIndex: number): void;"));
    }

    @Test
    @EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
    void theCompilerAcceptsTheDeclarationsAndAnApplicationWrittenAgainstThem(@TempDir Path temp) throws Exception {
        Path project = temp.toRealPath();
        generate().result().writeTo(project.resolve(".micronaut/types"));
        Files.writeString(project.resolve("tsconfig.json"), TSCONFIG);
        Files.createDirectories(project.resolve("src"));
        Files.writeString(project.resolve("src/books.ts"), BOOKS);
        String keep = System.getenv("MICRONAUT_TYPINGS_KEEP");
        if (keep != null) {
            // a copy to look at when the declarations do not type-check
            generate().result().writeTo(Path.of(keep, ".micronaut/types"));
            Files.writeString(Path.of(keep, "tsconfig.json"), TSCONFIG);
            Files.createDirectories(Path.of(keep, "src"));
            Files.writeString(Path.of(keep, "src/books.ts"), BOOKS);
        }

        long start = System.nanoTime();
        List<String[]> diagnostics = check(project);
        long millis = (System.nanoTime() - start) / 1_000_000;
        Map<String, Integer> byCode = new TreeMap<>();
        Map<String, String> example = new TreeMap<>();
        int inApplication = 0;
        for (String[] diagnostic : diagnostics) {
            byCode.merge(diagnostic[3], 1, Integer::sum);
            example.putIfAbsent(diagnostic[3], project.relativize(Path.of(diagnostic[0])) + "(" + diagnostic[1] + "): " + diagnostic[4]);
            if (diagnostic[0].contains("/src/")) {
                inApplication++;
            }
        }
        System.out.printf("type check of the declarations and the application: %d errors in %d ms%n", diagnostics.size(), millis);
        byCode.forEach((code, count) -> System.out.printf("  %s x%d, for example %s%n", code, count, example.get(code)));
        assertEquals(0, inApplication, "the application type-checks");
        assertEquals(0, diagnostics.size(), "the declarations type-check");

        // and the declarations are precise enough to refuse wrong code
        Files.writeString(project.resolve("src/mistakes.ts"), MISTAKES);
        List<String[]> mistakes = check(project);
        mistakes.forEach(mistake -> System.out.printf("  caught: line %s %s %s%n", mistake[1], mistake[3], mistake[4]));
        assertEquals(List.of("4", "6", "7", "8"), mistakes.stream().map(mistake -> mistake[1]).distinct().toList());
    }

    /** What Java returns later: a stage and a publisher of one item are awaited, a publisher of many is iterated. */
    private static final String ASYNC = """
        import type { JavaFuture, JavaPublisher, JavaSinglePublisher, int } from "micronaut";

        export async function read(count: JavaFuture<int>, newest: JavaSinglePublisher<string>, titles: JavaPublisher<string>): Promise<string> {
            const total: int = await count;
            const first: string | null = await newest;
            let all = "";
            for await (const title of titles) {
                all += title.toUpperCase();
            }
            return all + total + first;
        }
        """;

    private static final String ASYNC_MISTAKES = """
        import type { JavaPublisher, JavaSinglePublisher } from "micronaut";

        export async function wrong(newest: JavaSinglePublisher<string>, titles: JavaPublisher<string>) {
            const first: string = await newest;
            const title: string = await titles;
        }
        """;

    @Test
    @EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
    void aStageIsAwaitedAndAPublisherOfManyItemsIsIterated(@TempDir Path temp) throws Exception {
        Path project = temp.toRealPath();
        generate().result().writeTo(project.resolve(".micronaut/types"));
        Files.writeString(project.resolve("tsconfig.json"), TSCONFIG);
        Files.createDirectories(project.resolve("src"));
        Files.writeString(project.resolve("src/async.ts"), ASYNC);
        assertEquals(List.of(), check(project).stream().map(diagnostic -> diagnostic[1] + " " + diagnostic[3] + " " + diagnostic[4]).toList());

        // a Mono that completes without an item gives null, and a publisher of many items is not a promise
        Files.writeString(project.resolve("src/mistakes.ts"), ASYNC_MISTAKES);
        List<String[]> mistakes = check(project);
        mistakes.forEach(mistake -> System.out.printf("  caught: line %s %s %s%n", mistake[1], mistake[3], mistake[4]));
        assertEquals(List.of("4", "5"), mistakes.stream().map(mistake -> mistake[1]).distinct().toList());
    }

    @Test
    @EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
    void theLanguageServiceCompletesAndDocumentsTheJavaApi(@TempDir Path temp) throws Exception {
        // What an editor shows comes from the compiler's language service, asked here through its API
        Path project = temp.toRealPath();
        generate().result().writeTo(project.resolve(".micronaut/types"));
        Files.writeString(project.resolve("tsconfig.json"), TSCONFIG);
        Files.createDirectories(project.resolve("src"));
        String editing = """
            import { HttpResponse } from "java:io.micronaut.http";
            const factory = HttpResponse.ok;
            const response = HttpResponse.ok("x").status;
            """;
        Path file = project.resolve("src/editing.ts");
        Files.writeString(file, editing);

        try (TscApiClient client = TscApiClient.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)) {
            JsonNode snapshot = client.request("createSnapshot", Map.of("openProjects", List.of(project.resolve("tsconfig.json").toString())));
            Map<String, Object> session = new LinkedHashMap<>();
            session.put("snapshot", snapshot.get("snapshot").getLongValue());
            session.put("project", snapshot.get("projects").get(0).get("id").getStringValue());

            // after "HttpResponse." the static factories, after "HttpResponse.ok("x")." the instance methods
            List<String> statics = completions(client, session, file, editing.indexOf("HttpResponse.ok;") + "HttpResponse.".length());
            List<String> instance = completions(client, session, file, editing.indexOf(".status;") + 1);
            System.out.println("completions after HttpResponse.: " + statics.stream().limit(12).toList() + " of " + statics.size());
            System.out.println("completions on the response: " + instance.stream().limit(12).toList() + " of " + instance.size());
            assertTrue(statics.containsAll(List.of("ok", "notFound", "created", "status")), statics.toString());
            assertTrue(instance.containsAll(List.of("body", "status", "header", "getHeaders", "getStatus")), instance.toString());

            Map<String, Object> at = new LinkedHashMap<>(session);
            at.put("file", file.toString());
            at.put("position", editing.indexOf("HttpResponse.ok;") + "HttpResponse.".length());
            JsonNode symbol = client.request("getSymbolAtPosition", at);
            Map<String, Object> documented = new LinkedHashMap<>(session);
            documented.put("symbol", symbol.get("reference").getValue());
            JsonNode comment = client.request("getDocumentationComment", documented);
            System.out.println("documentation of HttpResponse.ok: " + comment.getValue());
            assertTrue(String.valueOf(comment.getValue()).contains("OK"), String.valueOf(comment.getValue()));
        }
    }

    private static List<String> completions(TscApiClient client, Map<String, Object> session, Path file, int position) {
        Map<String, Object> params = new LinkedHashMap<>(session);
        params.put("file", file.toString());
        params.put("position", position);
        List<String> names = new ArrayList<>();
        for (JsonNode entry : client.request("getCompletionsAtPosition", params).get("entries").values()) {
            names.add(entry.get("name").getStringValue());
        }
        return names;
    }

    private static List<String[]> check(Path project) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(System.getProperty("micronaut.typescript.tsc"), "-p", project.toString(), "--pretty", "false")
            .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        List<String[]> diagnostics = new ArrayList<>();
        for (String line : output.split("\n")) {
            Matcher matcher = DIAGNOSTIC.matcher(line);
            if (matcher.matches()) {
                Path file = Path.of(matcher.group(1));
                diagnostics.add(new String[] {(file.isAbsolute() ? file : project.resolve(file)).toString(), matcher.group(2), matcher.group(3), matcher.group(4), matcher.group(5)});
            } else if (line.contains("error TS")) {
                diagnostics.add(new String[] {"", "0", "0", "TS?", line});
            }
        }
        return diagnostics;
    }

    /**
     * @param result The declarations
     * @param millis The time the first generation took
     * @param documentationMillis The time reading the documentation took
     * @param secondMillis The time a second generation took, with the JVM warm
     */
    public record Generated(JavaApiTypings.Result result, long millis, long documentationMillis, long secondMillis) {
    }

    /**
     * Generates the declarations of the Micronaut and Jakarta Inject API on this test's class path.
     *
     * @return The declarations and how long they took
     * @throws IOException If the class path cannot be read
     */
    public static Generated generate() throws IOException {
        List<Path> classpath = new ArrayList<>();
        List<Path> sources = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(System.getProperty("path.separator"))) {
            Path path = Path.of(entry);
            if (entry.endsWith("/build/classes/java/main")) {
                classpath.add(path);
                sources.add(path.resolve("../../../../src/main/java").normalize());
            } else if (entry.contains("/build/libs/micronaut-") && entry.endsWith(".jar")) {
                // a module of this build: its sources are beside its jar
                classpath.add(path);
                sources.add(path.resolve("../../../src/main/java").normalize());
            } else if (path.getFileName().toString().startsWith("jakarta.inject-api")) {
                classpath.add(path);
            }
        }
        long start = System.nanoTime();
        Map<String, Map<String, String>> documentation = JavadocReader.read(sources, PACKAGES);
        long documented = System.nanoTime();
        JavaApiTypings.Result result = JavaApiTypings.generate(classpath, PACKAGES, documentation);
        long generated = System.nanoTime();
        JavaApiTypings.generate(classpath, PACKAGES, documentation);
        long second = System.nanoTime();
        return new Generated(result, (generated - documented) / 1_000_000, (documented - start) / 1_000_000, (second - generated) / 1_000_000);
    }
}
