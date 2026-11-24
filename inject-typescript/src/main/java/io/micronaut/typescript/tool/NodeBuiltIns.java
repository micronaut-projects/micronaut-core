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

import java.util.Set;

/**
 * The modules of Node.js the run time does not have, by which the build tells a file of an npm package that needs one
 * from a file that needs a package that is not installed.
 *
 * <p>The run time keeps the list too, with what to use in place of each module, and the build cannot depend on the run
 * time: {@code NodeBuiltInsSpec} of {@code inject-typescript-test} fails where the two differ. The modules the run time
 * has are {@link NodeTypings#MODULES}.</p>
 */
final class NodeBuiltIns {

    /**
     * The modules of Node.js that the run time does not have, without the {@code node:} scheme. A name below one, as
     * {@code fs/promises}, is a module of Node.js too.
     */
    static final Set<String> ABSENT = Set.of("async_hooks", "child_process", "cluster", "console", "constants", "crypto", "dgram", "diagnostics_channel", "dns",
        "domain", "fs", "http", "http2", "https", "inspector", "module", "net", "os", "perf_hooks", "process", "punycode", "querystring", "readline", "repl",
        "sqlite", "stream", "string_decoder", "sys", "test", "timers", "tls", "trace_events", "tty", "url", "v8", "vm", "wasi", "worker_threads", "zlib");

    private static final String SCHEME = "node:";

    private NodeBuiltIns() {
    }

    /**
     * @param specifier What a file imports or requires, where no package of that name is installed
     * @return Whether it names a module of Node.js that the run time does not have: by the {@code node:} scheme, which
     *     names nothing else, or by the bare name of one
     */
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
