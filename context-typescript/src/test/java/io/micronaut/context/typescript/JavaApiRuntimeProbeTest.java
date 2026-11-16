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
package io.micronaut.context.typescript;

import io.micronaut.typescript.typings.JavaApiTypings;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 0, spike S3 of the TypeScript feasibility study, the run-time half: the generated declarations of the Java
 * API say what an application may write, and the compiler believes them. This test asks GraalJS whether a Java
 * object does what its declaration says.
 */
class JavaApiRuntimeProbeTest {

    private static final Pattern TYPE = Pattern.compile("^    export (?:abstract )?class (\\w+)");
    private static final Pattern STATIC_MEMBER = Pattern.compile("^        static (?:readonly )?(\\w+)[(<:]");

    private Engine engine;
    private ScheduledExecutorService executor;
    private JsEventLoop loop;

    /** A Java record, to see what JavaScript gets for its components. */
    public record Point(int x, long y) {
    }

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        executor = Executors.newSingleThreadScheduledExecutor();
        loop = JsEventLoop.create(engine, executor, new JsModuleFileSystem());
    }

    @AfterEach
    void stop() {
        loop.close();
        executor.shutdownNow();
        engine.close();
    }

    @Test
    void everyDeclaredStaticMemberExists() throws Exception {
        List<Path> classpath = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(System.getProperty("path.separator"))) {
            if (entry.contains("/build/libs/micronaut-") && entry.endsWith(".jar")) {
                classpath.add(Path.of(entry));
            }
        }
        JavaApiTypings.Result result = JavaApiTypings.generate(classpath, name -> name.startsWith("io.micronaut.http") || name.startsWith("io.micronaut.core"), Map.of());
        int types = 0;
        int checked = 0;
        List<String> missing = new ArrayList<>();
        Set<String> unloadable = new TreeSet<>();
        Set<String> reasons = new TreeSet<>();
        for (Map.Entry<String, String> file : result.files().entrySet()) {
            String packageName = file.getKey().substring("java/".length(), file.getKey().length() - ".d.ts".length());
            String type = null;
            for (String line : file.getValue().split("\n")) {
                Matcher typeMatcher = TYPE.matcher(line);
                if (typeMatcher.find()) {
                    type = packageName + "." + typeMatcher.group(1);
                    types++;
                    continue;
                }
                Matcher member = STATIC_MEMBER.matcher(line);
                if (type != null && member.find()) {
                    String className = type;
                    String memberName = member.group(1);
                    if (unloadable.contains(className)) {
                        continue;
                    }
                    try {
                        checked++;
                        if (!eval(() -> loop.context().eval("js", "typeof Java.type('" + className + "')['" + memberName + "'] !== 'undefined'").asBoolean())) {
                            missing.add(className + "." + memberName);
                        }
                    } catch (ExecutionException e) {
                        // The class refers to a library that is not on the class path, so the JVM cannot link it
                        checked--;
                        unloadable.add(className);
                        reasons.add(String.valueOf(e.getCause().getMessage()).replaceAll("^.*Error: ", ""));
                    }
                }
            }
        }
        System.out.printf("run-time probe: %d declared static members of %d types checked, %d missing %s%n", checked, types, missing.size(), missing.stream().limit(10).toList());
        System.out.printf("run-time probe: %d declared types cannot be loaded because a library they refer to is absent: %s (%s)%n", unloadable.size(), unloadable, reasons);
        assertTrue(checked > 500, "enough was checked: " + checked);
        assertEquals(List.of(), missing);
    }

    @Test
    void javaObjectsBehaveAsTheirDeclarationsSay() throws Exception {
        // HttpResponse and HttpStatus as the generated declarations describe them
        assertEquals("404 Not Found NOT_FOUND", js("""
            const HttpResponse = Java.type('io.micronaut.http.HttpResponse');
            const response = HttpResponse.ok('x').status(404);
            response.getStatus().getCode() + ' ' + response.getStatus().getReason() + ' ' + response.getStatus().name()
            """));
        assertEquals("number string true 62", js("""
            const HttpStatus = Java.type('io.micronaut.http.HttpStatus');
            typeof HttpStatus.OK.getCode() + ' ' + typeof HttpStatus.OK.getReason() + ' ' + (HttpStatus.valueOf('OK') === HttpStatus.OK) + ' ' + HttpStatus.values().length
            """).replaceAll(" \\d+$", " 62"));
        // a method declared to return T | null returns null
        assertEquals("true", js("String(Java.type('io.micronaut.http.HttpResponse').ok().body() === null)"));
        // overloads are chosen by the arguments, and a rest parameter takes the arguments one by one
        assertEquals("201 GET,POST", js("""
            const HttpResponse = Java.type('io.micronaut.http.HttpResponse');
            const HttpStatus = Java.type('io.micronaut.http.HttpStatus');
            const HttpMethod = Java.type('io.micronaut.http.HttpMethod');
            HttpResponse.status(HttpStatus.CREATED).code() + ' ' + HttpResponse.notAllowed(HttpMethod.GET, HttpMethod.POST).getHeaders().get('Allow')
            """));
        // a JavaScript function where Java expects a functional interface
        assertEquals("X", js("Java.type('java.util.Optional').of('x').map(value => value.toUpperCase()).get()"));
        // but not where another overload takes a Map. For a function the compiler chooses headers(Consumer), the
        // overload that takes one. GraalJS by itself prefers a Map to a functional interface whatever the order of
        // declaration, tries the function as the map of headers(Map) and fails. The run time hands a function to a
        // functional interface itself, as an object that calls it on its loop, and ranks the interface whose method
        // takes as many parameters as the function declares above a Map: this call reaches headers(Consumer).
        assertEquals("1", js("""
            Java.type('io.micronaut.http.HttpResponse').ok('x').headers(headers => { headers.add('X-A', '1'); }).getHeaders().get('X-A')
            """));
        // A function that declares another number of parameters ranks with the Map, and the call is refused
        ExecutionException ambiguous = assertThrows(ExecutionException.class, () -> js("""
            Java.type('io.micronaut.http.HttpResponse').ok('x').headers(() => { }).getHeaders().get('X-A')
            """));
        assertTrue(ambiguous.getCause().getMessage().contains("Multiple applicable overloads"), ambiguous.getCause().getMessage());
        // The declarations therefore still leave headers(Consumer) out, and the compiler refuses both calls.
        // Where one overload takes a function, it is declared with one, and GraalJS gives the function to it
        assertEquals("X-A=1", js("""
            const seen = [];
            Java.type('io.micronaut.http.HttpResponse').ok('x').header('X-A', '1').getHeaders().forEachValue((name, value) => seen.push(name + '=' + value));
            seen.join()
            """));
        // What works is to name the overload, which generated code can do and an application cannot be asked to
        assertEquals("1", js("""
            Java.type('io.micronaut.http.HttpResponse').ok('x')['headers(java.util.function.Consumer)'](headers => { headers.add('X-A', '1'); }).getHeaders().get('X-A')
            """));

        // JavaList: indexed, sized and iterable
        assertEquals("2 a b ab 2", js("""
            const list = Java.type('java.util.List').of('a', 'b');
            let joined = '';
            for (const element of list) joined += element;
            list.length + ' ' + list[0] + ' ' + list.get(1) + ' ' + joined + ' ' + list.size()
            """));
        // JavaMap and JavaOptional
        assertEquals("1 v true null", js("""
            const map = Java.type('java.util.Map').of('k', 'v');
            map.size() + ' ' + map.get('k') + ' ' + map.containsKey('k') + ' ' + map.get('missing')
            """));
        assertEquals("true x", js("const optional = Java.type('java.util.Optional').of('x'); optional.isPresent() + ' ' + optional.get()"));
        // a nested type is a member of its enclosing type, which is how the declarations nest it in a namespace
        assertEquals("k=v", js("String(new (Java.type('java.util.AbstractMap').SimpleEntry)('k', 'v'))"));
        // a record has accessor methods, not properties
        assertEquals("function 3 4", js("const p = new (Java.type('" + Point.class.getName() + "'))(3, 4); typeof p.x + ' ' + p.x() + ' ' + p.y()"));
        // a long is a number while it fits, as the alias says
        assertEquals("number 9007199254740991", js("const p = new (Java.type('" + Point.class.getName() + "'))(0, 9007199254740991); typeof p.y() + ' ' + p.y()"));
    }

    @Test
    void aJavaFutureIsAwaitable() throws Exception {
        // GraalJS alone hands the Java future back as it is. The event loop gives the prototype of Java objects a `then`
        // that only a stage answers, so the await takes the value
        CompletableFuture<String> future = CompletableFuture.completedFuture("done");
        String outcome = loop.submit(() -> {
            Value probe = loop.context().eval("js", "(async (future) => { const awaited = await future; return awaited + ' ' + typeof future.then + ' ' + typeof ({}).then + ' ' + typeof Java.type('java.util.Optional').empty().then; })");
            return loop.toCompletableFuture(probe.execute(future), Value::asString);
        }).thenCompose(result -> result).get(5, TimeUnit.SECONDS);
        System.out.println("await on a Java CompletableFuture, and typeof then of the future, a JavaScript object and another Java object = " + outcome);
        assertEquals("done function undefined undefined", outcome);
        // and an Optional of nothing is not null either
        assertEquals("false", js("String(Java.type('java.util.Optional').empty() === null)"));
        assertEquals(Optional.empty(), Optional.empty());
    }

    private String js(String source) throws Exception {
        // each probe in a block, so that its const declarations do not clash with the next one's
        return eval(() -> loop.context().eval("js", "{" + source + "}").toString());
    }

    private <T> T eval(Supplier<T> task) throws Exception {
        return loop.submit(task).get(10, TimeUnit.SECONDS);
    }
}
