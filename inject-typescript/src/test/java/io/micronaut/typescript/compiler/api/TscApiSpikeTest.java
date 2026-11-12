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
package io.micronaut.typescript.compiler.api;

import io.micronaut.json.tree.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 0, spike S1 of the TypeScript feasibility study: can Java drive {@code tsc --api} end to end? The tests need
 * the compiler executable of {@link TscApiClient#COMPILER_VERSION}, named by the system property
 * {@code micronaut.typescript.tsc}.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
class TscApiSpikeTest {

    private static final String TSCONFIG = """
        {
          "compilerOptions": {
            "target": "es2023",
            "module": "esnext",
            "moduleResolution": "bundler",
            "strict": true,
            "experimentalDecorators": true,
            "rootDir": "src",
            "outDir": "dist",
            "sourceMap": true,
            "types": []
          },
          "include": ["src", "types"]
        }
        """;

    /** What the typings generator would write for the Java annotations on the classpath. */
    private static final String JAVA_TYPINGS = """
        declare module "java:jakarta.inject" {
            export const Singleton: ClassDecorator;
            export function Named(value: string): ClassDecorator & ParameterDecorator;
        }
        declare module "java:io.micronaut.http.annotation" {
            export function Controller(value?: string): ClassDecorator;
            export function Get(value?: string): MethodDecorator;
            export const PathVariable: ParameterDecorator;
        }
        declare module "micronaut" {
            export type int = number;
        }
        """;

    private static final String BOOKS = """
        // Les livres de la bibliothèque ☕ — non-ASCII text ahead of every declaration
        import { Singleton, Named } from "java:jakarta.inject";
        import { Controller, Get, PathVariable } from "java:io.micronaut.http.annotation";
        import type { int } from "micronaut";

        export interface Book {
            title: string;
            pages: int;
        }

        export interface BookRepository {
            findById(id: int): Promise<Book | null>;
        }

        @Singleton
        export class BookService {
            constructor(private readonly books: BookRepository, @Named("audit") private readonly audit: string[]) {}

            find(id: int): Promise<Book | null> {
                return this.books.findById(id);
            }
        }

        @Controller("/books")
        export class BookController {
            constructor(private readonly service: BookService) {}

            @Get("/{id}")
            show(@PathVariable id: int): Promise<Book | null> {
                return this.service.find(id);
            }
        }
        """;

    private static Path tsc() {
        return Path.of(System.getProperty("micronaut.typescript.tsc"));
    }

    @Test
    void extractsTheModelOfADecoratedProject(@TempDir Path temp) throws IOException {
        Path project = temp.toRealPath();
        write(project.resolve("tsconfig.json"), TSCONFIG);
        write(project.resolve("types/java.d.ts"), JAVA_TYPINGS);
        write(project.resolve("src/books.ts"), BOOKS);

        try (TscApiClient client = TscApiClient.start(tsc(), project)) {
            Session session = Session.open(client, project.resolve("tsconfig.json"), null);
            assertEquals(List.of(), session.diagnostics(), "the project type-checks");

            TscSourceFile file = session.sourceFile(project.resolve("src/books.ts"));
            List<ClassModel> classes = new Extractor(session).extract(List.of(file));
            classes.forEach(type -> System.out.println(type.describe()));

            assertEquals(List.of("BookService", "BookController"), classes.stream().map(ClassModel::name).toList());

            ClassModel service = classes.get(0);
            assertEquals(List.of("\"java:jakarta.inject\".Singleton"), names(service.decorators()));
            MethodModel constructor = service.methods().get(0);
            assertEquals("constructor", constructor.name());
            ParameterModel books = constructor.parameters().get(0);
            assertEquals("books", books.name());
            assertEquals("BookRepository", books.checkedType());
            assertEquals(List.of("private", "readonly"), books.modifiers());
            assertTrue(books.typeReferences().get("BookRepository").endsWith("/src/books\".BookRepository"), books.typeReferences().toString());
            ParameterModel audit = constructor.parameters().get(1);
            assertEquals("string[]", audit.checkedType());
            assertEquals(List.of("\"java:jakarta.inject\".Named"), names(audit.decorators()));
            assertEquals(List.of("audit"), audit.decorators().get(0).arguments());

            ClassModel controller = classes.get(1);
            assertEquals(List.of("\"java:io.micronaut.http.annotation\".Controller"), names(controller.decorators()));
            assertEquals(List.of("/books"), controller.decorators().get(0).arguments());
            MethodModel show = controller.methods().get(1);
            assertEquals("show", show.name());
            assertEquals(List.of("\"java:io.micronaut.http.annotation\".Get"), names(show.decorators()));
            assertEquals("Promise<Book | null>", show.returnType());
            ParameterModel id = show.parameters().get(0);
            // The checker erases the alias, the type node keeps it: int is what selects the Java type
            assertEquals("number", id.checkedType());
            assertEquals(Map.of("int", "\"micronaut\".int"), id.typeReferences());
            assertEquals(List.of("\"java:io.micronaut.http.annotation\".PathVariable"), names(id.decorators()));

            JsonNode emit = session.emit();
            assertFalse(emit.get("emitSkipped").getBooleanValue());
            String javascript = Files.readString(project.resolve("dist/books.js"));
            assertTrue(javascript.contains("__decorate"), "legacy decorators are downleveled");
            assertTrue(javascript.contains("from \"java:jakarta.inject\""), "the java: imports survive for the runtime module loader");
            assertTrue(Files.exists(project.resolve("dist/books.js.map")));
            System.out.println("--- dist/books.js\n" + javascript);
            System.out.println("round trips: " + client.getRequestCount());
        }
    }

    @Test
    void readsTheOperatorOfAUnaryExpression(@TempDir Path temp) throws IOException {
        Path project = temp.toRealPath();
        write(project.resolve("tsconfig.json"), TSCONFIG);
        write(project.resolve("src/unary.ts"), """
            let a = 0;
            export function change(): number {
                ++a;
                a--;
                --a;
                a++;
                return -a + (!a ? 1 : 0) + +a + ~a;
            }
            """);

        try (TscApiClient client = TscApiClient.start(tsc(), project)) {
            Session session = Session.open(client, project.resolve("tsconfig.json"), null);
            TscSourceFile file = session.sourceFile(project.resolve("src/unary.ts"));
            List<String> operators = new ArrayList<>();
            for (int node = 1; node < file.nodeCount(); node++) {
                if (file.is(node, "PrefixUnaryExpression") || file.is(node, "PostfixUnaryExpression")) {
                    operators.add(file.kindName(node) + " " + file.operatorName(node));
                }
            }
            assertEquals(List.of("PrefixUnaryExpression PlusPlusToken", "PostfixUnaryExpression MinusMinusToken",
                "PrefixUnaryExpression MinusMinusToken", "PostfixUnaryExpression PlusPlusToken",
                "PrefixUnaryExpression MinusToken", "PrefixUnaryExpression ExclamationToken",
                "PrefixUnaryExpression PlusToken", "PrefixUnaryExpression TildeToken"), operators);
        }
    }

    @Test
    void reportsTypeErrorsOfSourcesHeldInMemory(@TempDir Path temp) throws IOException {
        Path project = temp.toRealPath();
        // Nothing is written to disk: the snapshot request carries the files
        Map<String, String> files = new LinkedHashMap<>();
        files.put(project.resolve("tsconfig.json").toString(), TSCONFIG);
        files.put(project.resolve("types/java.d.ts").toString(), JAVA_TYPINGS);
        files.put(project.resolve("src/broken.ts").toString(), """
            // café
            import { Singleton } from "java:jakarta.inject";

            @Singleton
            export class Broken {
                count: number = "three";
            }
            """);

        try (TscApiClient client = TscApiClient.start(tsc(), project)) {
            Session session = Session.open(client, project.resolve("tsconfig.json"), files);
            List<JsonNode> diagnostics = session.diagnostics();
            System.out.println("diagnostics: " + diagnostics);
            assertEquals(1, diagnostics.size());
            JsonNode diagnostic = diagnostics.get(0);
            assertEquals(2322, diagnostic.get("code").getIntValue());
            assertEquals("Type 'string' is not assignable to type 'number'.", diagnostic.get("text").getStringValue());
            assertTrue(diagnostic.get("fileName").getStringValue().endsWith("/src/broken.ts"));
            assertEquals(5, diagnostic.get("startPosition").get("line").getIntValue());

            TscSourceFile file = session.sourceFile(project.resolve("src/broken.ts"));
            int declaration = file.list(file.root(), "statements").stream().filter(node -> file.is(node, "ClassDeclaration")).findFirst().orElseThrow();
            assertEquals("Broken", file.text(file.child(declaration, "name")));
            // Positions count UTF-16 code units, as a Java string does, so they hold after the é
            assertTrue(file.sourceText(declaration).strip().startsWith("@Singleton"), file.sourceText(declaration));
            assertFalse(Files.exists(project.resolve("src")));
        }
    }

    @Test
    void measuresAProjectOfSeveralHundredClasses(@TempDir Path temp) throws IOException {
        for (int fileCount : new int[] {100, 500}) {
            Path project = Files.createDirectories(temp.toRealPath().resolve("scale-" + fileCount));
            write(project.resolve("tsconfig.json"), TSCONFIG);
            write(project.resolve("types/java.d.ts"), JAVA_TYPINGS);
            List<Path> sources = new ArrayList<>();
            for (int i = 0; i < fileCount; i++) {
                Path source = project.resolve("src/module" + i + ".ts");
                write(source, generatedModule(i));
                sources.add(source);
            }

            long start = System.nanoTime();
            try (TscApiClient client = TscApiClient.start(tsc(), project)) {
                long started = System.nanoTime();
                Session session = Session.open(client, project.resolve("tsconfig.json"), null);
                long opened = System.nanoTime();
                assertEquals(List.of(), session.diagnostics());
                long checked = System.nanoTime();
                List<TscSourceFile> files = new ArrayList<>();
                for (Path source : sources) {
                    files.add(session.sourceFile(source));
                }
                long fetched = System.nanoTime();
                List<ClassModel> classes = new Extractor(session).extract(files);
                long extracted = System.nanoTime();
                session.emit();
                long emitted = System.nanoTime();

                assertEquals(2 * fileCount, classes.size());
                ClassModel last = classes.get(classes.size() - 1);
                assertEquals("Controller" + (fileCount - 1), last.name());
                assertEquals(4, last.methods().size());
                System.out.printf(
                    "%d files, %d classes, %d nodes: start %d ms, snapshot %d ms, check %d ms, fetch+decode %d ms, extract %d ms, emit %d ms, total %d ms, %d round trips%n",
                    fileCount, classes.size(), files.stream().mapToInt(TscSourceFile::nodeCount).sum(),
                    millis(start, started), millis(started, opened), millis(opened, checked), millis(checked, fetched),
                    millis(fetched, extracted), millis(extracted, emitted), millis(start, emitted), client.getRequestCount()
                );
            }
        }
    }

    private static String generatedModule(int i) {
        String previous = i == 0 ? "" : "import { Service" + (i - 1) + " } from \"./module" + (i - 1) + "\";\n";
        String dependency = i == 0 ? "" : ", private readonly previous: Service" + (i - 1);
        return """
            import { Singleton, Named } from "java:jakarta.inject";
            import { Controller, Get, PathVariable } from "java:io.micronaut.http.annotation";
            import type { int } from "micronaut";
            %1$s
            export interface Entity%2$d {
                id: int;
                name: string;
            }

            export interface Repository%2$d {
                findById(id: int): Promise<Entity%2$d | null>;
                findAll(): Promise<Entity%2$d[]>;
            }

            @Singleton
            export class Service%2$d {
                constructor(private readonly repository: Repository%2$d, @Named("audit") private readonly audit: string[]%3$s) {}

                find(id: int): Promise<Entity%2$d | null> {
                    return this.repository.findById(id);
                }

                all(): Promise<Entity%2$d[]> {
                    return this.repository.findAll();
                }
            }

            @Controller("/entities%2$d")
            export class Controller%2$d {
                constructor(private readonly service: Service%2$d) {}

                @Get("/{id}")
                show(@PathVariable id: int): Promise<Entity%2$d | null> {
                    return this.service.find(id);
                }

                @Get("/")
                list(): Promise<Entity%2$d[]> {
                    return this.service.all();
                }

                @Get("/count")
                async count(): Promise<int> {
                    return (await this.service.all()).length;
                }
            }
            """.formatted(previous, i, dependency);
    }

    private static long millis(long from, long to) {
        return (to - from) / 1_000_000;
    }

    private static List<String> names(List<DecoratorModel> decorators) {
        return decorators.stream().map(DecoratorModel::qualifiedName).toList();
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /** One snapshot of one project. */
    private record Session(TscApiClient client, long snapshot, String project) {

        static Session open(TscApiClient client, Path tsconfig, Map<String, String> inMemoryFiles) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("openProjects", List.of(tsconfig.toString()));
            if (inMemoryFiles != null) {
                params.put("fileSystem", Map.of("kind", "layer", "files", inMemoryFiles));
            }
            JsonNode response = client.request("createSnapshot", params);
            JsonNode projects = response.get("projects");
            assertEquals(1, projects.size());
            return new Session(client, response.get("snapshot").getLongValue(), projects.get(0).get("id").getStringValue());
        }

        Map<String, Object> params() {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("snapshot", snapshot);
            params.put("project", project);
            return params;
        }

        Map<String, Object> params(String name, Object value) {
            Map<String, Object> params = params();
            params.put(name, value);
            return params;
        }

        List<JsonNode> diagnostics() {
            List<JsonNode> all = new ArrayList<>();
            for (String method : List.of("getConfigFileParsingDiagnostics", "getProgramDiagnostics", "getSyntacticDiagnostics", "getSemanticDiagnostics")) {
                client.request(method, params()).values().forEach(all::add);
            }
            return all;
        }

        TscSourceFile sourceFile(Path file) {
            byte[] encoded = client.requestBinary("getSourceFile", params("file", file.toString()));
            return new TscSourceFile(encoded, TscSyntax.forVersion(TscApiClient.COMPILER_VERSION));
        }

        JsonNode emit() {
            return client.request("emit", params());
        }
    }

    private record DecoratorModel(String qualifiedName, List<String> arguments) {
    }

    private record ParameterModel(String name, List<String> modifiers, List<DecoratorModel> decorators, String declaredType,
                                  Map<String, String> typeReferences, String checkedType) {
    }

    private record MethodModel(String name, List<DecoratorModel> decorators, List<ParameterModel> parameters, String returnType) {
    }

    private record ClassModel(String file, String name, List<DecoratorModel> decorators, List<MethodModel> methods) {
        String describe() {
            StringBuilder builder = new StringBuilder("class " + name + " " + decorators + "\n");
            for (MethodModel method : methods) {
                builder.append("  ").append(method.name()).append(' ').append(method.decorators()).append(" -> ").append(method.returnType()).append('\n');
                for (ParameterModel parameter : method.parameters()) {
                    builder.append("    ").append(parameter).append('\n');
                }
            }
            return builder.toString();
        }
    }

    /**
     * Reads classes, their decorators, constructors and methods from the syntax, then asks the checker in a handful
     * of project-wide round trips what every decorator and type name refers to and what type every parameter has.
     */
    private static final class Extractor {
        private static final long SYMBOL_FLAG_ALIAS = 1L << 21;

        private final Session session;
        /** Identifier nodes whose symbol is needed, as (file, node). */
        private final List<Object[]> lookups = new ArrayList<>();
        private final List<String> lookupNames = new ArrayList<>();
        private final List<String> parameterHandles = new ArrayList<>();
        private final List<String> parameterTypes = new ArrayList<>();

        Extractor(Session session) {
            this.session = session;
        }

        List<ClassModel> extract(List<TscSourceFile> files) {
            // 1. Syntax only: note which nodes need the checker
            List<Runnable> deferred = new ArrayList<>();
            List<ClassModel> classes = new ArrayList<>();
            for (TscSourceFile file : files) {
                for (int statement : file.list(file.root(), "statements")) {
                    if (file.is(statement, "ClassDeclaration")) {
                        collectClass(file, statement, classes, deferred);
                    }
                }
            }
            // 2. The checker, for the whole project at once
            resolveLookups();
            resolveParameterTypes();
            // 3. Build the records now that every answer is in
            deferred.forEach(Runnable::run);
            return classes;
        }

        private void collectClass(TscSourceFile file, int declaration, List<ClassModel> classes, List<Runnable> deferred) {
            String name = file.text(file.child(declaration, "name"));
            List<int[]> decorators = decorators(file, declaration);
            List<Runnable> methodBuilders = new ArrayList<>();
            List<MethodModel> methods = new ArrayList<>();
            for (int member : file.list(declaration, "members")) {
                boolean constructor = file.is(member, "Constructor");
                if (!constructor && !file.is(member, "MethodDeclaration")) {
                    continue;
                }
                String methodName = constructor ? "constructor" : file.text(file.child(member, "name"));
                List<int[]> methodDecorators = decorators(file, member);
                int returnTypeNode = file.child(member, "type");
                String returnType = returnTypeNode == 0 ? null : file.sourceText(returnTypeNode).strip();
                List<Runnable> parameterBuilders = new ArrayList<>();
                List<ParameterModel> parameters = new ArrayList<>();
                for (int parameter : file.list(member, "parameters")) {
                    String parameterName = file.text(file.child(parameter, "name"));
                    List<String> modifiers = new ArrayList<>();
                    for (int modifier : file.list(parameter, "modifiers")) {
                        if (!file.is(modifier, "Decorator")) {
                            modifiers.add(file.sourceText(modifier).strip());
                        }
                    }
                    List<int[]> parameterDecorators = decorators(file, parameter);
                    int typeNode = file.child(parameter, "type");
                    String declaredType = typeNode == 0 ? null : file.sourceText(typeNode).strip();
                    Map<String, Integer> references = new LinkedHashMap<>();
                    if (typeNode != 0) {
                        collectTypeReferences(file, typeNode, references);
                    }
                    int typeSlot = parameterHandles.size();
                    parameterHandles.add(file.handle(parameter));
                    parameterBuilders.add(() -> {
                        Map<String, String> resolved = new LinkedHashMap<>();
                        references.forEach((reference, lookup) -> resolved.put(reference, lookupNames.get(lookup)));
                        parameters.add(new ParameterModel(parameterName, modifiers, build(file, parameterDecorators), declaredType, resolved, parameterTypes.get(typeSlot)));
                    });
                }
                methodBuilders.add(() -> {
                    parameterBuilders.forEach(Runnable::run);
                    methods.add(new MethodModel(methodName, build(file, methodDecorators), parameters, returnType));
                });
            }
            deferred.add(() -> {
                methodBuilders.forEach(Runnable::run);
                classes.add(new ClassModel(file.fileName(), name, build(file, decorators), methods));
            });
        }

        /** @return For each decorator, the decorator expression node and the lookup slot of its name. */
        private List<int[]> decorators(TscSourceFile file, int declaration) {
            List<int[]> decorators = new ArrayList<>();
            for (int modifier : file.list(declaration, "modifiers")) {
                if (file.is(modifier, "Decorator")) {
                    int expression = file.child(modifier, "expression");
                    int name = file.is(expression, "CallExpression") ? file.child(expression, "expression") : expression;
                    decorators.add(new int[] {expression, lookup(file, name)});
                }
            }
            return decorators;
        }

        private List<DecoratorModel> build(TscSourceFile file, List<int[]> decorators) {
            List<DecoratorModel> models = new ArrayList<>();
            for (int[] decorator : decorators) {
                List<String> arguments = new ArrayList<>();
                if (file.is(decorator[0], "CallExpression")) {
                    for (int argument : file.list(decorator[0], "arguments")) {
                        String text = file.text(argument);
                        arguments.add(text != null ? text : file.sourceText(argument).strip());
                    }
                }
                models.add(new DecoratorModel(lookupNames.get(decorator[1]), arguments));
            }
            return models;
        }

        private void collectTypeReferences(TscSourceFile file, int node, Map<String, Integer> references) {
            if (file.is(node, "TypeReference")) {
                int typeName = file.child(node, "typeName");
                if (file.is(typeName, "Identifier")) {
                    references.put(file.text(typeName), lookup(file, typeName));
                }
            }
            for (int child : file.children(node)) {
                collectTypeReferences(file, child, references);
            }
        }

        private int lookup(TscSourceFile file, int identifier) {
            lookups.add(new Object[] {file, identifier});
            return lookups.size() - 1;
        }

        private void resolveLookups() {
            if (lookups.isEmpty()) {
                return;
            }
            List<String> handles = lookups.stream().map(lookup -> ((TscSourceFile) lookup[0]).handle((Integer) lookup[1])).toList();
            JsonNode symbols = session.client().request("getSymbolsAtLocations", session.params("locations", handles));
            // An imported name is an alias: follow it to the declaration it stands for
            List<Object> references = new ArrayList<>();
            List<Integer> aliases = new ArrayList<>();
            List<TscApiClient.Request> aliasRequests = new ArrayList<>();
            for (int i = 0; i < symbols.size(); i++) {
                JsonNode symbol = symbols.get(i);
                assertFalse(symbol.isNull(), "no symbol at " + handles.get(i));
                // A reference goes back to the compiler as it came
                Object reference = symbol.get("reference").getValue();
                references.add(reference);
                if ((symbol.get("flags").getLongValue() & SYMBOL_FLAG_ALIAS) != 0) {
                    aliases.add(i);
                    aliasRequests.add(new TscApiClient.Request("getAliasedSymbol", session.params("symbol", reference)));
                }
            }
            List<JsonNode> aliased = session.client().batch(aliasRequests);
            for (int i = 0; i < aliases.size(); i++) {
                references.set(aliases.get(i), aliased.get(i).get("reference").getValue());
            }
            List<TscApiClient.Request> nameRequests = references.stream()
                .map(reference -> new TscApiClient.Request("getFullyQualifiedName", session.params("symbol", reference)))
                .toList();
            for (JsonNode name : session.client().batch(nameRequests)) {
                lookupNames.add(name.getStringValue());
            }
        }

        private void resolveParameterTypes() {
            if (parameterHandles.isEmpty()) {
                return;
            }
            JsonNode types = session.client().request("getTypeAtLocations", session.params("locations", parameterHandles));
            List<TscApiClient.Request> requests = new ArrayList<>();
            for (JsonNode type : types.values()) {
                requests.add(new TscApiClient.Request("typeToString", session.params("type", type.get("id").getLongValue())));
            }
            for (JsonNode text : session.client().batch(requests)) {
                parameterTypes.add(text.getStringValue());
            }
        }
    }
}
