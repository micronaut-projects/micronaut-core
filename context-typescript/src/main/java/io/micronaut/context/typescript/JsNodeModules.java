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

import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Source;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The modules of Node.js the run time answers an import of. There is no Node.js: five modules that need nothing but
 * the language are written for the run time, each a subset of what Node.js has, and are imported with the
 * {@code node:} scheme or by their bare name. The other modules of Node.js, which read files, open sockets or start
 * processes, are not there, and an import of one fails with a message that names what an application uses instead.
 */
@Internal
final class JsNodeModules {

    private static final String SCHEME = "node:";
    // beside what the build writes for an application, which a native image includes
    private static final String RESOURCES = "/META-INF/micronaut/typescript/node/";
    // the file of each module that is written for the run time, by the name it is imported by
    private static final Map<String, String> PRESENT = Map.of(
        "events", "events.js",
        "buffer", "buffer.js",
        "path", "path.js",
        "path/posix", "path.js",
        "util", "util.js",
        "assert", "assert.js",
        "assert/strict", "assert-strict.js");
    private static final String JAVA_API = "the Java API of Micronaut or of the JDK, imported with the java: scheme";
    // the modules of Node.js that are not there, each with what an application uses in its place
    private static final Map<String, String> ABSENT = Map.ofEntries(
        Map.entry("async_hooks", "the propagated context of Micronaut, io.micronaut.core.propagation.PropagatedContext"),
        Map.entry("child_process", "java.lang.ProcessBuilder, imported from java:java.lang"),
        Map.entry("cluster", "the event loops of the application, which micronaut.typescript.event-loops counts"),
        Map.entry("console", "the global console"),
        Map.entry("constants", JAVA_API),
        Map.entry("crypto", "the global crypto of the Web Crypto API, crypto.subtle included, or java.security, imported with the java: scheme"),
        Map.entry("dgram", "the classes of java.net or of Netty, imported with the java: scheme"),
        Map.entry("diagnostics_channel", JAVA_API),
        Map.entry("dns", "java.net.InetAddress, imported from java:java.net"),
        Map.entry("domain", JAVA_API),
        Map.entry("fs", "the ResourceLoader of Micronaut, imported from java:io.micronaut.core.io, or java.nio.file.Files, imported from java:java.nio.file"),
        Map.entry("http", "a controller of Micronaut to serve requests, and the global fetch or the HttpClient of Micronaut to send them"),
        Map.entry("http2", "a controller of Micronaut to serve requests, and the global fetch or the HttpClient of Micronaut to send them"),
        Map.entry("https", "a controller of Micronaut to serve requests, and the global fetch or the HttpClient of Micronaut to send them"),
        Map.entry("inspector", JAVA_API),
        Map.entry("module", "an import, which the build resolves"),
        Map.entry("net", "the classes of java.net or of Netty, imported with the java: scheme"),
        Map.entry("os", "process.platform and process.arch, or java.lang.System, imported from java:java.lang"),
        Map.entry("perf_hooks", "the global performance"),
        Map.entry("process", "the global process, which has env, platform, arch, pid and cwd()"),
        Map.entry("punycode", "the global URL, which makes the host of an address ASCII"),
        Map.entry("querystring", "the global URLSearchParams"),
        Map.entry("readline", JAVA_API),
        Map.entry("repl", JAVA_API),
        Map.entry("sqlite", "Micronaut Data or JDBC"),
        Map.entry("stream", "the streams of the web: the global ReadableStream, WritableStream and TransformStream"),
        Map.entry("string_decoder", "the global TextDecoder, which decodes a stream of bytes with { stream: true }"),
        Map.entry("sys", JAVA_API),
        Map.entry("test", "Vitest, or a class of tests with the annotations of JUnit"),
        Map.entry("timers", "the global setTimeout, setInterval and setImmediate"),
        Map.entry("tls", "the classes of java.net or of Netty, imported with the java: scheme"),
        Map.entry("trace_events", JAVA_API),
        Map.entry("tty", JAVA_API),
        Map.entry("url", "the global URL and URLSearchParams"),
        Map.entry("v8", JAVA_API),
        Map.entry("vm", JAVA_API),
        Map.entry("wasi", JAVA_API),
        Map.entry("worker_threads", "@ExecuteOn, which runs a method in a worker context of an executor"),
        Map.entry("zlib", "java.util.zip, imported with the java: scheme"));

    private static final Map<String, byte[]> SOURCES = new ConcurrentHashMap<>();
    private static volatile @Nullable Source utilSource;

    private JsNodeModules() {
    }

    /**
     * @param specifier What is imported, as the loader hands it over
     * @return The name after the {@code node:} scheme, or null if the specifier has none
     */
    static @Nullable String schemeName(String specifier) {
        int scheme = specifier.lastIndexOf(SCHEME);
        return scheme < 0 || scheme > 0 && specifier.charAt(scheme - 1) != '/' ? null : specifier.substring(scheme + SCHEME.length());
    }

    /**
     * Gives the path of a module of Node.js. It is the specifier with the scheme, {@code node:events}, and no path of
     * a file: the loader of the engine keeps a module it was asked for with a scheme by the specifier, and one it was
     * asked for by a bare name by its path. With one text for both, {@code node:events} and {@code events} are one
     * module, and a class of it is the same class to whatever imports it.
     *
     * @param name The name of a module of Node.js, without the scheme
     * @return Where the module is to the loader. A module that is not there has a path too, the reading of which
     *     fails with the reason; a name that Node.js does not know has one as well.
     */
    static Path path(String name) {
        return JsModulePath.of(SCHEME + name);
    }

    /**
     * @param path A path the loader asks for
     * @return The name of the module of Node.js it is the path of, without the scheme, or null if it is none
     */
    static @Nullable String name(Path path) {
        String text = path.toString();
        return text.startsWith(SCHEME) ? text.substring(SCHEME.length()) : null;
    }

    /**
     * @param name A name something is imported by
     * @return Where the module of Node.js of that name is, or null if the name is none of Node.js
     */
    static @Nullable Path bare(String name) {
        return PRESENT.containsKey(name) || ABSENT.containsKey(root(name)) ? path(name) : null;
    }

    /**
     * @return The names of the modules that are written for the run time, without the scheme
     */
    static Set<String> names() {
        return PRESENT.keySet();
    }

    /**
     * @param name The name of a module of Node.js, without the scheme
     * @return Whether it is a module that is not there
     */
    static boolean isAbsent(String name) {
        return !PRESENT.containsKey(name);
    }

    /**
     * @param name The name of a module of Node.js, without the scheme
     * @return The JavaScript of the module
     * @throws IOException With what to use in its place, if the module is not there
     */
    static byte[] content(String name) throws IOException {
        String file = PRESENT.get(name);
        if (file == null) {
            throw new IOException(absent(name));
        }
        byte[] source = SOURCES.get(file);
        if (source == null) {
            try (InputStream stream = JsNodeModules.class.getResourceAsStream(RESOURCES + file)) {
                if (stream == null) {
                    throw new java.nio.file.NoSuchFileException(SCHEME + name);
                }
                source = stream.readAllBytes();
            }
            SOURCES.put(file, source);
        }
        return source;
    }

    /**
     * @return The module {@code node:util} as a source that needs no loader: the console of a context that has no
     *     modules writes what it logs with its functions
     */
    static Source utilSource() {
        Source source = utilSource;
        if (source == null) {
            try {
                source = Source.newBuilder("js", new String(content("util"), StandardCharsets.UTF_8), "node:util")
                    .mimeType("application/javascript+module")
                    .buildLiteral();
            } catch (IOException e) {
                throw new UncheckedIOException("The module node:util of the run time cannot be read", e);
            }
            utilSource = source;
        }
        return source;
    }

    /**
     * @param name The name of a module of Node.js, without the scheme
     * @return Why an import of it fails
     */
    static String absent(String name) {
        String instead = ABSENT.get(root(name));
        return "The module node:" + name + " of Node.js is not supported: Micronaut runs TypeScript on GraalJS, without Node.js, and has only "
            + "node:events, node:buffer, node:path, node:util and node:assert, each as a subset. Use "
            + (instead != null ? instead : JAVA_API) + " instead";
    }

    // fs/promises is a module of fs
    private static String root(String name) {
        int slash = name.indexOf('/');
        return slash < 0 ? name : name.substring(0, slash);
    }
}
