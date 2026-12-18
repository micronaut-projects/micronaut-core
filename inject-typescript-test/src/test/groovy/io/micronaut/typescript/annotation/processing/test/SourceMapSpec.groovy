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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.json.JsonMapper
import io.micronaut.typescript.tool.TypeScriptCompile
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * A compilation that is asked to has each module carry its source map, for a debugger: the map names the file the
 * source was compiled from, so that a debugger shows the TypeScript a developer edits and stops where a breakpoint
 * is set in it.
 */
@Requires({ System.getProperty("micronaut.typescript.tsc") })
class SourceMapSpec extends Specification {

    private static final String COMMENT = "//# sourceMappingURL="
    private static final String MODULES = "META-INF/micronaut/typescript/modules/"

    private static final String SOURCE = '''\
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Greeter {
    greet(name: string): string {
        console.log("greeting", name);
        return `Hello ${name}`;
    }
}
'''

    @TempDir
    Path directory

    void "a module carries its source map where the compilation is asked to, and names a file beside it otherwise"() {
        given:
        Path source = directory.resolve("src")
        Files.createDirectories(source.resolve("app"))
        Files.writeString(source.resolve("app/greeter.ts"), SOURCE)

        when: "a compilation as a build runs it"
        String plain = compile(source, "plain", false, false)

        then: "the module names the map the compiler wrote beside it, which is not kept"
        plain.readLines().last() == COMMENT + "greeter.js.map"

        when: "a compilation for a run that is debugged"
        String mapped = compile(source, "mapped", true, false)
        String comment = mapped.readLines().last()
        Map<String, Object> map = JsonMapper.createDefault().readValue(comment.substring(comment.indexOf(',') + 1).decodeBase64(), Map)

        then: "the module is the same, but for its last line"
        mapped.readLines().dropRight(1) == plain.readLines().dropRight(1)
        comment.startsWith(COMMENT + "data:application/json;base64,")

        and: "the map is the compiler's, and names the file the source was compiled from"
        map.version == 3
        map.sources == [source.resolve("app/greeter.ts").toUri().toString()]
        !map.sourceRoot
        (map.mappings as String).count(";") >= mapped.readLines().size() - 2
    }

    void "a compilation that keeps its output compiles the sources again where it is asked for source maps"() {
        given:
        Path source = directory.resolve("src")
        Files.createDirectories(source.resolve("app"))
        Files.writeString(source.resolve("app/greeter.ts"), SOURCE)

        expect: "the output that was kept without source maps is not that of a compilation with them"
        compile(source, "kept", false, true).readLines().last() == COMMENT + "greeter.js.map"
        compile(source, "kept", true, true).readLines().last().startsWith(COMMENT + "data:")
        compile(source, "kept", true, true).readLines().last().startsWith(COMMENT + "data:")
        compile(source, "kept", false, true).readLines().last() == COMMENT + "greeter.js.map"
    }

    private String compile(Path source, String name, boolean sourceMaps, boolean incremental) {
        Path output = directory.resolve(name + "/classes")
        List<Path> classpath = System.getProperty("java.class.path").split(File.pathSeparator).collect { Path.of(it) }
        ByteArrayOutputStream told = new ByteArrayOutputStream()
        boolean compiled = new TypeScriptCompile(Path.of(System.getProperty("micronaut.typescript.tsc")), [source], classpath, output, directory.resolve(name + "/work"),
            TypeScriptCompile.DEFAULT_PACKAGES, []).sourceMaps(sourceMaps).incremental(incremental).run(new PrintStream(told, true))
        assert compiled: told.toString()
        return Files.readString(output.resolve(MODULES + "app/greeter.js"))
    }
}
