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
package io.micronaut.typescript.tool;

import io.micronaut.typescript.typings.NodeTypings;

import java.util.Map;
import java.util.Set;

/**
 * The modules of Node.js the run time does not have, by which the build tells a file of an npm package that needs one
 * from a file that needs a package that is not installed.
 *
 * <p>The run time keeps the list too, with what to use in place of each module, which the build says of a package that
 * needs one, and the build cannot depend on the run time: {@code NodeBuiltInsSpec} of {@code inject-typescript-test}
 * fails where the two differ, in a name or in what they say of one. The modules the run time
 * has are {@link NodeTypings#MODULES}.</p>
 */
final class NodeBuiltIns {

    private static final String JAVA_API = "the Java API of Micronaut or of the JDK, imported with the java: scheme";

    /**
     * The modules of Node.js that the run time does not have, without the {@code node:} scheme, each with what an
     * application uses in its place. A name below one, as {@code fs/promises}, is a module of Node.js too.
     */
    static final Map<String, String> INSTEAD = Map.ofEntries(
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

    /**
     * The names of the modules of Node.js that the run time does not have.
     */
    static final Set<String> ABSENT = INSTEAD.keySet();

    private static final String SCHEME = "node:";

    private NodeBuiltIns() {
    }

    /**
     * @param specifier What a file imports or requires, where no package of that name is installed
     * @return Whether it names a module of Node.js that the run time does not have: by the {@code node:} scheme, which
     *     names nothing else, or by the bare name of one
     */
    /**
     * @param specifier What a file imports or requires
     * @return The name of the module of Node.js it means: without the scheme and without what is below the module
     */
    static String module(String specifier) {
        String name = specifier.startsWith(SCHEME) ? specifier.substring(SCHEME.length()) : specifier;
        int slash = name.indexOf('/');
        return slash < 0 ? name : name.substring(0, slash);
    }

    /**
     * @param module The name of a module of Node.js, as {@link #module(String)} gives it
     * @return What an application uses in its place, or the Java API in general for a module the list does not know
     */
    static String instead(String module) {
        return INSTEAD.getOrDefault(module, JAVA_API);
    }

    static boolean isAbsent(String specifier) {
        if (NodeTypings.module(specifier) != null) {
            return false;
        }
        if (specifier.startsWith(SCHEME)) {
            return true;
        }
        int slash = specifier.indexOf('/');
        return ABSENT.contains(slash < 0 ? specifier : specifier.substring(0, slash));
    }
}
