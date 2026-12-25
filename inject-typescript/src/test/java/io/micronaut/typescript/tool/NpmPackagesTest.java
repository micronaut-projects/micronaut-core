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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which module each name of a package stands for, read from a {@code node_modules} directory.
 */
class NpmPackagesTest {

    @TempDir
    Path directory;

    @Test
    void theNamesOfAPackageAreItsExportsAndThoseOfWhatItDependsOn() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "@scope/runner/package.json", """
            {"name": "@scope/runner", "type": "module",
             "exports": {".": {"types": "./dist/index.d.ts", "default": "./dist/index.js"},
                         "./utils": {"import": "./dist/utils.js", "require": "./dist/utils.cjs"},
                         "./*": "./*"},
             "dependencies": {"paths": "^1.0.0", "old": "^1.0.0", "@types/paths": "^1.0.0"}}""");
        write(nodeModules, "@scope/runner/dist/index.js", "export {};");
        write(nodeModules, "@scope/runner/dist/index.d.ts", "export {};");
        write(nodeModules, "@scope/runner/dist/utils.js", "export {};");
        write(nodeModules, "@scope/runner/dist/utils.cjs", "module.exports = {};");
        // conditions select the module format, among alternatives where an export lists them, and a file ending in
        // .mjs is a module whatever the package says
        write(nodeModules, "paths/package.json", """
            {"name": "paths", "main": "./dist/index.cjs",
             "exports": {".": [{"import": {"types": "./dist/index.d.mts", "default": "./dist/index.mjs"}, "require": "./dist/index.cjs"}, "./dist/index.cjs"]}}""");
        write(nodeModules, "paths/dist/index.mjs", "export {};");
        write(nodeModules, "paths/dist/index.cjs", "module.exports = {};");
        // a package in the CommonJS format has nothing the run time can import
        write(nodeModules, "old/package.json", "{\"name\": \"old\", \"main\": \"index.js\"}");
        write(nodeModules, "old/index.js", "module.exports = {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("@scope/runner", "absent"));

        // "./*" stands for every module of the package by its path
        assertEquals(Map.of(
            "@scope/runner", "/node_modules/@scope/runner/dist/index.js",
            "@scope/runner/utils", "/node_modules/@scope/runner/dist/utils.js",
            "@scope/runner/dist/index.js", "/node_modules/@scope/runner/dist/index.js",
            "@scope/runner/dist/utils.js", "/node_modules/@scope/runner/dist/utils.js",
            "old", "/node_modules/old/index.js.module.js",
            "paths", "/node_modules/paths/dist/index.mjs"), packages.imports());
        assertEquals(List.of(
            "/node_modules/@scope/runner/dist/index.js",
            "/node_modules/@scope/runner/dist/utils.js",
            "/node_modules/paths/dist/index.mjs"), packages.files().keySet().stream().sorted().toList());
        assertEquals(1, packages.leftOut().size());
        assertTrue(packages.leftOut().stream().anyMatch(reason -> reason.startsWith("absent: ")), packages.leftOut().toString());
        // a named package that is not installed fails the tool, and declarations are not missed
        assertEquals(List.of("absent"), NpmPackages.notInstalled(nodeModules, List.of("@scope/runner", "absent", "@types/node")));

        Path output = directory.resolve("classes");
        packages.writeTo(output);
        assertTrue(Files.isRegularFile(output.resolve("META-INF/micronaut/typescript/modules/node_modules/paths/dist/index.mjs")));
        assertEquals(List.of(
            "@scope/runner /node_modules/@scope/runner/dist/index.js",
            "@scope/runner/utils /node_modules/@scope/runner/dist/utils.js",
            "@scope/runner/dist/index.js /node_modules/@scope/runner/dist/index.js",
            "@scope/runner/dist/utils.js /node_modules/@scope/runner/dist/utils.js",
            "paths /node_modules/paths/dist/index.mjs",
            "old /node_modules/old/index.js.module.js"), Files.readAllLines(output.resolve(NpmPackages.IMPORTS_FILE)));
    }

    @Test
    void aPackageInTheCommonJsFormatIsWrittenAsModules() throws Exception {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "tools/package.json", """
            {"name": "tools", "main": "lib", "dependencies": {"shared": "^1.0.0", "modern": "^1.0.0"},
             "exports": {".": {"require": "./lib/index.js"}, "./extra": "./lib/extra.cjs"}}""");
        write(nodeModules, "tools/lib/index.js", """
            #!/usr/bin/env node
            // require("not-this") and exports.notThis = 1
            'use strict'; /* exports.norThis = 1 */
            __exportStar(require("./star"), exports);
            function __exportStar(from, to) { for (const name in from) if (!(name in to)) to[name] = from[name]; }
            exports.version = require('./data.json').version;
            exports.shared = require("shared");
            exports.modern = require("modern").name;
            exports.late = () => require("./cycle").first;
            exports.delete = "a word of JavaScript";
            Object.defineProperty(exports, "defined", { get: () => "defined \\"here\\"" });
            let fs = "none";
            try { fs = require("fs"); } catch (e) { fs = e.code; }
            exports.fs = fs;
            exports.place = __filename + " " + __dirname + " " + module.id;
            """);
        write(nodeModules, "tools/lib/star.js", "exports.first = 1; exports.second = 2; sloppy = 3;");
        write(nodeModules, "tools/lib/cycle.js", "exports.first = 'cycle'; exports.other = require('./index').version;");
        write(nodeModules, "tools/lib/extra.cjs", "module.exports = { one: 1, two, three };\nvar three = 3;\nfunction two() { return 2; }");
        write(nodeModules, "tools/lib/data.json", "{\"version\": \"1.2.3\"}");
        write(nodeModules, "tools/lib/never.js", "exports.never = true;");
        write(nodeModules, "shared/package.json", "{\"name\": \"shared\", \"main\": \"index\"}");
        write(nodeModules, "shared/index.js", "module.exports = function shared() { return 'shared'; };");
        write(nodeModules, "modern/package.json", "{\"name\": \"modern\", \"type\": \"module\", \"exports\": \"./index.js\"}");
        write(nodeModules, "modern/index.js", "export const name = 'modern';");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("tools"));

        assertEquals(List.of(), packages.leftOut());
        assertEquals(Map.of("tools", "/node_modules/tools/lib/index.js.module.js", "tools/extra", "/node_modules/tools/lib/extra.cjs.js.module.js",
            "shared", "/node_modules/shared/index.js.module.js", "modern", "/node_modules/modern/index.js"), packages.imports());
        // a file nothing requires is not taken
        assertEquals(List.of("/node_modules/shared/index.js", "/node_modules/shared/index.js.module.js", "/node_modules/tools/lib/cycle.js",
            "/node_modules/tools/lib/data.json.js", "/node_modules/tools/lib/extra.cjs.js", "/node_modules/tools/lib/extra.cjs.js.module.js",
            "/node_modules/tools/lib/index.js", "/node_modules/tools/lib/index.js.module.js", "/node_modules/tools/lib/star.js"),
            packages.converted().keySet().stream().sorted().toList());
        String index = packages.converted().get("/node_modules/tools/lib/index.js.module.js");
        assertTrue(index.contains("as defined, ") && index.contains("as delete, ") && index.contains("as first, ") && index.contains("as second, "), index);
        assertFalse(index.contains("as notThis") || index.contains("as norThis"), index);
        assertFalse(packages.converted().get("/node_modules/tools/lib/index.js").contains("from \"not-this\""), index);
        assertTrue(packages.converted().get("/node_modules/tools/lib/extra.cjs.js.module.js").contains("as one, __export1 as three, __export2 as two }"),
            packages.converted().get("/node_modules/tools/lib/extra.cjs.js.module.js"));
    }

    @Test
    void aPatternOfTheExportsStandsForTheFilesItMatchesAndNullHidesThem() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "kit/package.json", """
            {"name": "kit", "type": "module",
             "exports": {".": "./dist/index.js",
                         "./tools/*": {"import": "./dist/tools/*.js", "require": "./cjs/tools/*.cjs"},
                         "./tools/internal/*": null,
                         "./tools/special": "./dist/special.js",
                         "./locale/*.json": "./locale/*.json"}}""");
        write(nodeModules, "kit/dist/index.js", "export {};");
        write(nodeModules, "kit/dist/special.js", "export {};");
        write(nodeModules, "kit/dist/tools/hammer.js", "export {};");
        write(nodeModules, "kit/dist/tools/saws/fret.js", "export {};");
        write(nodeModules, "kit/dist/tools/internal/secret.js", "export {};");
        write(nodeModules, "kit/cjs/tools/hammer.cjs", "module.exports = {};");
        write(nodeModules, "kit/locale/en.json", "{}");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("kit"));

        // a name in full comes before a pattern, a * matches across directories, and what is no module is not taken
        assertEquals(Map.of(
            "kit", "/node_modules/kit/dist/index.js",
            "kit/tools/special", "/node_modules/kit/dist/special.js",
            "kit/tools/hammer", "/node_modules/kit/dist/tools/hammer.js",
            "kit/tools/saws/fret", "/node_modules/kit/dist/tools/saws/fret.js"), packages.imports());
        assertEquals(List.of(), packages.leftOut());
    }

    @Test
    void ofTwoPatternsThatSayAsMuchBeforeTheirStarTheLongerIsAskedFirst() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "kit/package.json", """
            {"name": "kit", "type": "module",
             "exports": {".": "./index.js",
                         "./tools/*": "./other/*.js",
                         "./tools/*.js": "./tools/*.js",
                         "./parts/*": null,
                         "./parts/*.js": "./parts/*.js"},
             "imports": {"#in/*": "./other/*.js", "#in/*.js": "./tools/*.js"}}""");
        write(nodeModules, "kit/index.js", "export { a } from \"#in/a.js\";");
        write(nodeModules, "kit/tools/a.js", "export const a = 1;");
        write(nodeModules, "kit/other/a.js.js", "export const a = 2;");
        write(nodeModules, "kit/parts/a.js", "export const a = 3;");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("kit"));

        assertEquals(Map.of(
            "kit", "/node_modules/kit/index.js",
            "kit/tools/a.js", "/node_modules/kit/tools/a.js",
            "kit/parts/a.js", "/node_modules/kit/parts/a.js"), packages.imports());
        assertEquals("export { a } from \"/node_modules/kit/tools/a.js\";", packages.converted().get("/node_modules/kit/index.js"));
    }

    @Test
    void aPackageInstalledBelowAnotherIsImportedByItsPath() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "runner/package.json", """
            {"name": "runner", "type": "module", "exports": "./index.js", "dependencies": {"joiner": "^2.0.0", "@marks/pad": "^1.0.0"}}""");
        write(nodeModules, "runner/index.js", "import joiner from 'joiner';\nexport * from \"@marks/pad\";\nconst other = import(\"other\");");
        // the versions runner needs, installed below it: one differs from that at the top, one is only there
        write(nodeModules, "runner/node_modules/joiner/package.json", """
            {"name": "joiner", "version": "2.0.0", "type": "module", "exports": "./two.js"}""");
        write(nodeModules, "runner/node_modules/joiner/two.js", "export {};");
        write(nodeModules, "runner/node_modules/@marks/pad/package.json", """
            {"name": "@marks/pad", "version": "1.2.0", "type": "module", "exports": "./pad.js"}""");
        write(nodeModules, "runner/node_modules/@marks/pad/pad.js", "import \"joiner\";");
        write(nodeModules, "joiner/package.json", "{\"name\": \"joiner\", \"version\": \"1.0.0\", \"type\": \"module\", \"exports\": \"./one.js\"}");
        write(nodeModules, "joiner/one.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("runner"));

        // what is imported at the top, the one installed below runner alone among it, and the paths written into the
        // modules of the packages that are given others
        assertEquals(Map.of("runner", "/node_modules/runner/index.js", "@marks/pad", "/node_modules/runner/node_modules/@marks/pad/pad.js"), packages.imports());
        assertEquals("import joiner from '/node_modules/runner/node_modules/joiner/two.js';\nexport * from \"/node_modules/runner/node_modules/@marks/pad/pad.js\";\n"
            + "const other = import(\"other\");", packages.converted().get("/node_modules/runner/index.js"));
        assertEquals("import \"/node_modules/runner/node_modules/joiner/two.js\";", packages.converted().get("/node_modules/runner/node_modules/@marks/pad/pad.js"));
        assertTrue(packages.converted().containsKey("/node_modules/runner/node_modules/joiner/two.js"));
        assertEquals(List.of(), packages.leftOut());
    }

    @Test
    void whatFollowsAStringThatHoldsTheStartOfACommentIsRead() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        // with exports, so that no file is taken but those the package requires
        write(nodeModules, "tools/package.json", "{\"name\": \"tools\", \"exports\": \"./index.js\"}");
        write(nodeModules, "tools/index.js", """
            exports.text = "see // here"; exports.afterString = require("./after-string").value;
            exports.quoted = 'it\\'s /* here'; exports.afterQuoted = require("./after-quoted").value; var closed = '*/';
            exports.template = `a // b ${require("./in-template").value + `/* ${1}`} // c`; exports.afterTemplate = require("./after-template").value;
            exports.expression = /[/"]\\/\\/|'/.test("//"); exports.afterExpression = require("./after-expression").value; // exports.notThis = require("./not-this")
            exports.half = 4 / 2; exports.url = "http://example.com/"; /* exports.norThis = require("./nor-this");
            exports.norThat = 1; */ exports.afterDivision = require("./after-division").value;
            """);
        for (String name : List.of("after-string", "after-quoted", "in-template", "after-template", "after-expression", "after-division", "not-this", "nor-this")) {
            write(nodeModules, "tools/" + name + ".js", "exports.value = 1;");
        }

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("tools"));

        assertEquals(List.of("/node_modules/tools/after-division.js", "/node_modules/tools/after-expression.js", "/node_modules/tools/after-quoted.js",
            "/node_modules/tools/after-string.js", "/node_modules/tools/after-template.js", "/node_modules/tools/in-template.js", "/node_modules/tools/index.js",
            "/node_modules/tools/index.js.module.js"), packages.converted().keySet().stream().sorted().toList());
        String index = packages.converted().get("/node_modules/tools/index.js.module.js");
        assertEquals(List.of("afterDivision", "afterExpression", "afterQuoted", "afterString", "afterTemplate", "expression", "half", "quoted", "template", "text", "url"),
            Pattern.compile(" as (\\w+)[,; ]").matcher(index).results().map(found -> found.group(1)).filter(name -> !name.equals("__require")).sorted().toList(), index);
    }

    @Test
    void theBuildIsToldOfAnEcmaScriptModuleThatIsRequiredWhereTheFileMayNeverComeTo() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "tools/package.json", """
            {"name": "tools", "main": "lib/index.js", "dependencies": {"always": "1", "both": "1", "optional": "1", "pretty": "1", "lazy": "1", "old": "1"}}""");
        write(nodeModules, "tools/lib/index.js", """
            var always = require("always");
            var both = require("both");
            try { exports.optional = require("optional"); } catch (e) { /* require("always") */ }
            if (process.env.PRETTY) exports.pretty = require("pretty");
            exports.lazy = function () { return require("lazy") || require("both"); };
            try { exports.old = require("old"); } catch (e) {}
            if (always.more) { exports.more = require("./more"); }
            """);
        write(nodeModules, "tools/lib/more.js", "exports.value = 1;");
        for (String name : List.of("always", "both", "optional", "pretty", "lazy")) {
            write(nodeModules, name + "/package.json", "{\"name\": \"" + name + "\", \"type\": \"module\", \"exports\": \"./index.js\"}");
            write(nodeModules, name + "/index.js", "export {};");
        }
        write(nodeModules, "old/package.json", "{\"name\": \"old\", \"main\": \"index.js\"}");
        write(nodeModules, "old/index.js", "exports.value = 1;");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("tools"));

        // a file of the same format runs where it is required, and so needs no warning; a module that the file
        // requires in any case is imported no sooner than it would be
        assertEquals(List.of("tools: /node_modules/tools/lib/index.js requires ECMAScript modules in a block or after a condition (optional, pretty, lazy): they are "
            + "imported when the file is loaded, whether or not the file comes to require them, and an error of one is not caught by the file"), packages.warnings());
        // and they are imported as before
        String index = packages.converted().get("/node_modules/tools/lib/index.js");
        for (String name : List.of("always", "both", "optional", "pretty", "lazy")) {
            assertTrue(index.contains(" from \"" + name + "\";\n"), index);
        }
        assertEquals(List.of(), packages.leftOut());
    }

    @Test
    void theBuildIsToldOfAModuleOfNodeTheRunTimeDoesNotHave() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "tools/package.json", "{\"name\": \"tools\", \"main\": \"index.js\", \"dependencies\": {\"modern\": \"1\", \"url\": \"1\"}}");
        write(nodeModules, "tools/index.js", """
            var fs = require("fs"); // require("net")
            var events = require("events"), util = require("node:util"), url = require("url"), absent = require("absent"), web = require("stream/web");
            exports.hint = "call require('net') or require(\\"tls\\") first";
            try { exports.spawn = require("node:child_process").spawn; } catch (e) {}
            exports.read = function () { return require("./read"); };
            """);
        write(nodeModules, "tools/read.js", "module.exports = require('fs/promises').readFile;");
        write(nodeModules, "tools/unused.js", "require('os');");
        // a package of the name of a module of Node.js is the package
        write(nodeModules, "url/package.json", "{\"name\": \"url\", \"main\": \"index.js\"}");
        write(nodeModules, "url/index.js", "exports.parse = function () {};");
        write(nodeModules, "modern/package.json", "{\"name\": \"modern\", \"type\": \"module\", \"exports\": \"./index.js\", \"dependencies\": {\"below\": \"1\"}}");
        write(nodeModules, "modern/index.js", """
            import { readFileSync } from "node:fs";
            import path from "path";
            import { parse } from "url";
            import "./local.js";
            // import "net";
            export const text = "import tls from 'tls'";
            export const os = () => import("os");
            export * from 'node:sea';
            """);
        write(nodeModules, "modern/local.js", "export {};");
        write(nodeModules, "modern/node_modules/below/package.json", "{\"name\": \"below\", \"type\": \"module\", \"exports\": \"./index.js\"}");
        write(nodeModules, "modern/node_modules/below/index.js", "import zlib from 'zlib';");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("tools"));

        assertEquals(List.of(
            "tools: /node_modules/tools/index.js requires modules of Node.js the run time does not have (fs, stream/web): the file fails when it runs",
            "tools: /node_modules/tools/index.js requires absent, which there is no module for: the file fails when it runs",
            "tools: /node_modules/tools/index.js requires modules of Node.js the run time does not have in a block or after a condition (node:child_process): "
                + "such a call fails if the file makes it",
            "tools: /node_modules/tools/read.js requires modules of Node.js the run time does not have (fs/promises): the file fails when it runs",
            "modern: /node_modules/modern/index.js imports modules of Node.js the run time does not have (node:fs, node:sea): the module fails when it is loaded",
            "modern: /node_modules/modern/index.js imports modules of Node.js the run time does not have with import() (os): such an import fails if the module "
                + "makes it",
            "below: /node_modules/modern/node_modules/below/index.js imports modules of Node.js the run time does not have (zlib): the module fails when it is "
                + "loaded"), packages.warnings());
        assertEquals(List.of(), packages.leftOut());
        // and of each package once, for whoever installed it: what it needs, in how many files, and what there is instead
        assertEquals(List.of(
            "tools: needs modules of Node.js the run time does not have (child_process, fs, stream) in 2 files. What of the package uses them fails. "
                + "In their place Micronaut has for child_process: java.lang.ProcessBuilder, imported from java:java.lang; "
                + "for fs: the ResourceLoader of Micronaut, imported from java:io.micronaut.core.io, or java.nio.file.Files, imported from java:java.nio.file; "
                + "for stream: the streams of the web: the global ReadableStream, WritableStream and TransformStream",
            "modern: needs modules of Node.js the run time does not have (fs, os, sea) in 1 file. What of the package uses them fails. "
                + "In their place Micronaut has for fs: the ResourceLoader of Micronaut, imported from java:io.micronaut.core.io, or java.nio.file.Files, "
                + "imported from java:java.nio.file; for os: process.platform and process.arch, or java.lang.System, imported from java:java.lang; "
                + "for sea: the Java API of Micronaut or of the JDK, imported with the java: scheme",
            "below: needs modules of Node.js the run time does not have (zlib) in 1 file. What of the package uses them fails. "
                + "In their place Micronaut has for zlib: java.util.zip, imported with the java: scheme"), packages.needs());
    }

    @Test
    void aPackageThatNpmLeftBelowAPackageAskedForIsImportedByItsNameAtTheTopWhereNoCopyIsThere() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        // as npm 11.19 installs Vitest: its mocker below it, and the spy the mocker depends on at the top
        write(nodeModules, "vitest/package.json", """
            {"name": "vitest", "type": "module", "exports": "./index.js", "dependencies": {"@vitest/mocker": "5.1.0", "shared": "^2.0.0"}}""");
        write(nodeModules, "vitest/index.js", "import '@vitest/mocker';\nimport 'shared';");
        write(nodeModules, "vitest/node_modules/@vitest/mocker/package.json", """
            {"name": "@vitest/mocker", "type": "module", "exports": {".": "./index.js", "./node": "./node.js"}, "dependencies": {"@vitest/spy": "5.1.0"}}""");
        write(nodeModules, "vitest/node_modules/@vitest/mocker/index.js", "import '@vitest/spy';");
        write(nodeModules, "vitest/node_modules/@vitest/mocker/node.js", "export {};");
        write(nodeModules, "vitest/node_modules/shared/package.json", "{\"name\": \"shared\", \"version\": \"2.0.0\", \"type\": \"module\", \"exports\": \"./two.js\"}");
        write(nodeModules, "vitest/node_modules/shared/two.js", "export {};");
        write(nodeModules, "@vitest/spy/package.json", "{\"name\": \"@vitest/spy\", \"type\": \"module\", \"exports\": \"./spy.js\"}");
        write(nodeModules, "@vitest/spy/spy.js", "export {};");
        // a version of shared that another package needs, at the top
        write(nodeModules, "shared/package.json", "{\"name\": \"shared\", \"version\": \"1.0.0\", \"type\": \"module\", \"exports\": \"./one.js\"}");
        write(nodeModules, "shared/one.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("vitest"));

        // the mocker is found by its name wherever it is imported from, and the copy of shared at the top stays its own
        assertEquals(Map.of(
            "vitest", "/node_modules/vitest/index.js",
            "@vitest/mocker", "/node_modules/vitest/node_modules/@vitest/mocker/index.js",
            "@vitest/mocker/node", "/node_modules/vitest/node_modules/@vitest/mocker/node.js",
            "@vitest/spy", "/node_modules/@vitest/spy/spy.js"), packages.imports());
        assertEquals("import '/node_modules/vitest/node_modules/@vitest/mocker/index.js';\nimport '/node_modules/vitest/node_modules/shared/two.js';",
            packages.converted().get("/node_modules/vitest/index.js"));
        assertEquals(List.of(), packages.leftOut());
    }

    @Test
    void aPackageLeftBelowTwoPackagesAskedForIsImportedByItsNameFromOneCopyAlone() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        // two versions of dep, one below each package asked for and none at the top, which export different modules
        write(nodeModules, "first/package.json", """
            {"name": "first", "type": "module", "exports": "./index.js", "dependencies": {"dep": "1.0.0"}}""");
        write(nodeModules, "first/index.js", "import 'dep';");
        write(nodeModules, "first/node_modules/dep/package.json", "{\"name\": \"dep\", \"version\": \"1.0.0\", \"type\": \"module\", \"exports\": \"./one.js\"}");
        write(nodeModules, "first/node_modules/dep/one.js", "export {};");
        write(nodeModules, "second/package.json", """
            {"name": "second", "type": "module", "exports": "./index.js", "dependencies": {"dep": "2.0.0"}}""");
        write(nodeModules, "second/index.js", "import 'dep/extra';");
        write(nodeModules, "second/node_modules/dep/package.json", """
            {"name": "dep", "version": "2.0.0", "type": "module", "exports": {".": "./two.js", "./extra": "./extra.js"}}""");
        write(nodeModules, "second/node_modules/dep/two.js", "export {};");
        write(nodeModules, "second/node_modules/dep/extra.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("first", "second"));

        // what dep exports at the top is that of the copy below first alone: dep/extra is not the module of another
        // version beside it
        assertEquals(Map.of(
            "first", "/node_modules/first/index.js",
            "second", "/node_modules/second/index.js",
            "dep", "/node_modules/first/node_modules/dep/one.js"), packages.imports());
        assertEquals(List.of("dep is installed below both first and second and at the top under neither: it is imported by its name from the copy below first"),
            packages.warnings());
        // each package asked for still imports its own copy
        assertEquals("import '/node_modules/second/node_modules/dep/extra.js';", packages.converted().get("/node_modules/second/index.js"));
    }

    @Test
    void aModuleTheCopyInstalledForAPackageDoesNotExportIsNotLoadedFromAnotherCopy() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        // the copy of dep below first, which is imported by its name at the top, exports dep/extra; the one below
        // second does not
        write(nodeModules, "first/package.json", """
            {"name": "first", "type": "module", "exports": "./index.js", "dependencies": {"dep": "2.0.0"}}""");
        write(nodeModules, "first/index.js", "import 'dep/extra';");
        write(nodeModules, "first/node_modules/dep/package.json", """
            {"name": "dep", "version": "2.0.0", "type": "module", "exports": {".": "./two.js", "./extra": "./extra.js"}}""");
        write(nodeModules, "first/node_modules/dep/two.js", "export {};");
        write(nodeModules, "first/node_modules/dep/extra.js", "export {};");
        write(nodeModules, "second/package.json", """
            {"name": "second", "type": "module", "exports": "./index.js", "dependencies": {"dep": "1.0.0"}}""");
        write(nodeModules, "second/index.js", "import 'dep';\nimport 'dep/extra';\nimport 'dep/one.js';\nconst later = () => import('dep/later');");
        write(nodeModules, "second/node_modules/dep/package.json", "{\"name\": \"dep\", \"version\": \"1.0.0\", \"type\": \"module\", \"exports\": \"./one.js\"}");
        write(nodeModules, "second/node_modules/dep/one.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("first", "second"));

        // second imports from its own copy what it does not export, a file of it included: each import is of a module
        // that throws, below a directory no package can be named, and loads neither the copy below first nor the file
        assertEquals("""
            import '/node_modules/second/node_modules/dep/one.js';
            import '/node_modules/.micronaut/not-exported/node_modules/second/node_modules/dep/extra.js';
            import '/node_modules/.micronaut/not-exported/node_modules/second/node_modules/dep/one.js.js';
            const later = () => import('/node_modules/.micronaut/not-exported/node_modules/second/node_modules/dep/later.js');""",
            packages.converted().get("/node_modules/second/index.js"));
        assertEquals("throw new Error(\"dep/extra is not exported by the copy of dep at /node_modules/second/node_modules/dep, which is the copy the importing module is given\");\n",
            packages.converted().get("/node_modules/.micronaut/not-exported/node_modules/second/node_modules/dep/extra.js"));
        assertEquals("/node_modules/first/node_modules/dep/extra.js", packages.imports().get("dep/extra"));
        assertEquals(List.of(
            "dep is installed below both first and second and at the top under neither: it is imported by its name from the copy below first",
            "second: /node_modules/second/index.js imports dep/extra, dep/one.js, which the copy installed for it does not export: the module fails when it is loaded",
            "second: /node_modules/second/index.js imports with import() dep/later, which the copy installed for it does not export: such an import fails if the module makes it"),
            packages.warnings());
    }

    @Test
    void aFileInTheCommonJsFormatDoesNotRequireFromAnotherCopyWhatItsOwnDoesNotExport() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "first/package.json", """
            {"name": "first", "type": "module", "exports": "./index.js", "dependencies": {"dep": "2.0.0"}}""");
        write(nodeModules, "first/index.js", "import 'dep/extra';");
        write(nodeModules, "first/node_modules/dep/package.json", """
            {"name": "dep", "version": "2.0.0", "type": "module", "exports": {".": "./two.js", "./extra": "./extra.js"}}""");
        write(nodeModules, "first/node_modules/dep/two.js", "export {};");
        write(nodeModules, "first/node_modules/dep/extra.js", "export {};");
        write(nodeModules, "legacy/package.json", """
            {"name": "legacy", "main": "index.js", "dependencies": {"dep": "1.0.0"}}""");
        write(nodeModules, "legacy/index.js", "exports.dep = require('dep');\nexports.extra = require('dep/extra');");
        write(nodeModules, "legacy/node_modules/dep/package.json", "{\"name\": \"dep\", \"version\": \"1.0.0\", \"type\": \"module\", \"exports\": \"./one.js\"}");
        write(nodeModules, "legacy/node_modules/dep/one.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("first", "legacy"));

        // dep/extra is exported at the top from the copy below first, and legacy's own copy has none: it is not
        // required from first's copy, and a call fails as on Node.js
        assertEquals("/node_modules/first/node_modules/dep/extra.js", packages.imports().get("dep/extra"));
        String legacy = packages.converted().get("/node_modules/legacy/index.js");
        assertTrue(legacy.contains("/node_modules/legacy/node_modules/dep/one.js"), legacy);
        assertFalse(legacy.contains("dep/extra\";\n") || legacy.contains("first/node_modules/dep"), legacy);
        assertTrue(packages.warnings().contains("legacy: /node_modules/legacy/index.js requires dep/extra, which the copy installed for it does not export: such a call fails if the file makes it"),
            String.join("\n", packages.warnings()));
    }

    @Test
    void aFileOfACopyThatSaysNothingOfWhatItExportsIsImportedFromThatCopy() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        // the copy of dep below first, imported by its name at the top, exports dep/extra.js; the one below second has
        // no exports, so every file of it is there to import, as on Node.js
        write(nodeModules, "first/package.json", """
            {"name": "first", "type": "module", "exports": "./index.js", "dependencies": {"dep": "2.0.0"}}""");
        write(nodeModules, "first/index.js", "import 'dep/extra.js';");
        write(nodeModules, "first/node_modules/dep/package.json", """
            {"name": "dep", "version": "2.0.0", "type": "module", "exports": {".": "./two.js", "./extra.js": "./extra.js"}}""");
        write(nodeModules, "first/node_modules/dep/two.js", "export {};");
        write(nodeModules, "first/node_modules/dep/extra.js", "export {};");
        write(nodeModules, "second/package.json", """
            {"name": "second", "type": "module", "exports": "./index.js", "dependencies": {"dep": "1.0.0"}}""");
        write(nodeModules, "second/index.js", "import 'dep';\nimport 'dep/extra.js';");
        write(nodeModules, "second/node_modules/dep/package.json", "{\"name\": \"dep\", \"version\": \"1.0.0\", \"type\": \"module\", \"main\": \"one.js\"}");
        write(nodeModules, "second/node_modules/dep/one.js", "export {};");
        write(nodeModules, "second/node_modules/dep/extra.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("first", "second"));

        assertEquals("import '/node_modules/second/node_modules/dep/one.js';\nimport '/node_modules/second/node_modules/dep/extra.js';",
            packages.converted().get("/node_modules/second/index.js"));
        // and the file is there for the run time
        assertTrue(packages.files().containsKey("/node_modules/second/node_modules/dep/extra.js")
            || packages.converted().containsKey("/node_modules/second/node_modules/dep/extra.js"));
        assertEquals(List.of("dep is installed below both first and second and at the top under neither: it is imported by its name from the copy below first"),
            packages.warnings());
    }

    @Test
    void aFileInTheCommonJsFormatRequiresAModuleOfAnOpenCopyFromThatCopy() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "first/package.json", """
            {"name": "first", "type": "module", "exports": "./index.js", "dependencies": {"dep": "2.0.0"}}""");
        write(nodeModules, "first/index.js", "import 'dep/extra.js';");
        write(nodeModules, "first/node_modules/dep/package.json", """
            {"name": "dep", "version": "2.0.0", "type": "module", "exports": {".": "./two.js", "./extra.js": "./extra.js"}}""");
        write(nodeModules, "first/node_modules/dep/two.js", "export {};");
        write(nodeModules, "first/node_modules/dep/extra.js", "export const version = 2;");
        write(nodeModules, "legacy/package.json", """
            {"name": "legacy", "main": "index.js", "dependencies": {"dep": "1.0.0"}}""");
        write(nodeModules, "legacy/index.js", "exports.extra = require('dep/extra.js');\nexports.up = require('dep/../first/index.js');\n"
            + "exports.helper = require('dep/helper.cjs');\nexports.data = require('dep/data.json');\nexports.module = require('dep/one');");
        write(nodeModules, "legacy/node_modules/dep/package.json", "{\"name\": \"dep\", \"version\": \"1.0.0\", \"type\": \"module\", \"main\": \"one.js\"}");
        write(nodeModules, "legacy/node_modules/dep/one.js", "export {};");
        write(nodeModules, "legacy/node_modules/dep/extra.js", "export const version = 1;");
        write(nodeModules, "legacy/node_modules/dep/helper.cjs", "exports.helper = true;");
        write(nodeModules, "legacy/node_modules/dep/data.json", "{\"data\": 1}");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("first", "legacy"));

        String legacy = packages.converted().get("/node_modules/legacy/index.js");
        assertTrue(legacy.contains(" from \"/node_modules/legacy/node_modules/dep/extra.js\";"), legacy);
        assertTrue(legacy.contains(" from \"/node_modules/legacy/node_modules/dep/one.js\";"), legacy);
        // the copy's files in the CommonJS format and its data are converted, as those of a package in that format
        assertTrue(legacy.contains(" from \"/node_modules/legacy/node_modules/dep/helper.cjs.js\";"), legacy);
        assertTrue(legacy.contains(" from \"/node_modules/legacy/node_modules/dep/data.json.js\";"), legacy);
        assertTrue(packages.converted().containsKey("/node_modules/legacy/node_modules/dep/helper.cjs.js")
            && packages.converted().containsKey("/node_modules/legacy/node_modules/dep/data.json.js"), packages.converted().keySet().toString());
        // and the copy's modules are not
        assertFalse(packages.converted().getOrDefault("/node_modules/legacy/node_modules/dep/one.js", "").contains("__module"),
            packages.converted().get("/node_modules/legacy/node_modules/dep/one.js"));
        // a subpath that leads out of the copy is not followed, and the copy at the top is not asked
        assertFalse(legacy.contains("first/node_modules/dep") || legacy.contains("/first/index.js\""), legacy);
        assertTrue(packages.warnings().contains("legacy: /node_modules/legacy/index.js requires dep/../first/index.js, which the copy installed for it does not have: "
            + "such a call fails if the file makes it"), String.join("\n", packages.warnings()));
    }

    @Test
    void aFileOfAnOpenCopyIsRequiredInTheFormatTheNearestPackageJsonSays() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "legacy/package.json", """
            {"name": "legacy", "main": "index.js", "dependencies": {"dep": "1.0.0"}}""");
        write(nodeModules, "legacy/index.js", "exports.helper = require('dep/helper.js');\nexports.old = require('dep/old/helper.js');\n"
            + "exports.feature = require('dep/feature');\nexports.odd = require('dep/odd$name.js');");
        // a copy of modules with no entry: its files are there all the same
        write(nodeModules, "legacy/node_modules/dep/package.json", "{\"name\": \"dep\", \"version\": \"1.0.0\", \"type\": \"module\", \"main\": \"absent.js\"}");
        write(nodeModules, "legacy/node_modules/dep/helper.js", "export const helper = true;");
        write(nodeModules, "legacy/node_modules/dep/odd$name.js", "export const odd = true;");
        write(nodeModules, "legacy/node_modules/dep/old/package.json", "{\"type\": \"commonjs\"}");
        write(nodeModules, "legacy/node_modules/dep/old/helper.js", "exports.old = true;");
        write(nodeModules, "legacy/node_modules/dep/feature/package.json", "{\"main\": \"entry.js\"}");
        write(nodeModules, "legacy/node_modules/dep/feature/entry.js", "export const feature = true;");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("legacy"));

        String legacy = packages.converted().get("/node_modules/legacy/index.js");
        // modules are imported as they are, and the file below a package.json that says commonjs is converted
        assertTrue(legacy.contains(" from \"/node_modules/legacy/node_modules/dep/helper.js\";"), legacy);
        assertTrue(legacy.contains(" from \"/node_modules/legacy/node_modules/dep/odd$name.js\";"), legacy);
        assertTrue(legacy.contains(" from \"/node_modules/legacy/node_modules/dep/feature/entry.js\";"), legacy);
        assertTrue(legacy.contains(" from \"/node_modules/legacy/node_modules/dep/old/helper.js\";"), legacy);
        assertTrue(packages.files().containsKey("/node_modules/legacy/node_modules/dep/helper.js")
            || packages.converted().containsKey("/node_modules/legacy/node_modules/dep/helper.js"), packages.files().keySet().toString());
        assertFalse(packages.converted().getOrDefault("/node_modules/legacy/node_modules/dep/helper.js", "").contains("__module"));
        assertTrue(packages.converted().get("/node_modules/legacy/node_modules/dep/old/helper.js").contains("__module"),
            packages.converted().keySet().toString());
        assertEquals(List.of(), packages.warnings().stream().filter(warning -> warning.contains("does not have")).toList());
    }

    @Test
    void theModuleThatStandsForWhatACopyDoesNotExportIsWrittenBelowTheModules() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "first/package.json", """
            {"name": "first", "type": "module", "exports": "./index.js", "dependencies": {"dep": "2.0.0"}}""");
        write(nodeModules, "first/index.js", "import 'dep/../../../../../../../../../../../../escaped';\nimport 'dep/a\\\\b';\nimport 'dep/hidden';\n"
            + "import 'dep/a?b';\nimport 'dep/con';\nimport 'dep/end.';");
        write(nodeModules, "first/node_modules/dep/package.json", """
            {"name": "dep", "version": "2.0.0", "type": "module", "exports": {".": "./two.js"}}""");
        write(nodeModules, "first/node_modules/dep/two.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("first"));
        Path output = directory.resolve("output");
        packages.writeTo(output);

        List<String> standIns = packages.converted().keySet().stream().filter(path -> path.contains("not-exported")).sorted().toList();
        assertEquals(6, standIns.size(), standIns.toString());
        assertEquals(5, standIns.stream().filter(path -> path.contains("/.digest-")).count(), standIns.toString());
        assertTrue(standIns.contains("/node_modules/.micronaut/not-exported/node_modules/first/node_modules/dep/hidden.js"), standIns.toString());
        for (String standIn : standIns) {
            assertTrue(standIn.matches("[A-Za-z0-9/._-]+"), standIn);
            assertFalse(standIn.contains(".."), standIn);
        }
        assertFalse(Files.exists(directory.resolve("escaped.js")) || Files.exists(output.resolve("escaped.js")));
        try (var written = Files.walk(directory)) {
            assertEquals(List.of(), written.filter(file -> file.getFileName().toString().startsWith("escaped")).toList());
        }
    }

    @Test
    void aNearerCopyOfAPackageHidesWhatACopyFurtherOutExports() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        // runner has dep 2 below it, which exports dep/extra; inner, below runner, has dep 1 below it, which does not,
        // and tool, beside inner, has a copy of dep that exports nothing
        write(nodeModules, "runner/package.json", """
            {"name": "runner", "type": "module", "exports": "./index.js", "dependencies": {"dep": "2.0.0", "inner": "1.0.0", "tool": "1.0.0"}}""");
        write(nodeModules, "runner/index.js", "import 'dep/extra';\nimport 'inner';\nimport 'tool';");
        write(nodeModules, "runner/node_modules/dep/package.json", """
            {"name": "dep", "version": "2.0.0", "type": "module", "exports": {".": "./two.js", "./extra": "./extra.js"}}""");
        write(nodeModules, "runner/node_modules/dep/two.js", "export {};");
        write(nodeModules, "runner/node_modules/dep/extra.js", "export {};");
        write(nodeModules, "runner/node_modules/inner/package.json", """
            {"name": "inner", "type": "module", "exports": "./inner.js", "dependencies": {"dep": "1.0.0"}}""");
        write(nodeModules, "runner/node_modules/inner/inner.js", "import 'dep/extra';");
        write(nodeModules, "runner/node_modules/inner/node_modules/dep/package.json", "{\"name\": \"dep\", \"version\": \"1.0.0\", \"type\": \"module\", \"exports\": \"./one.js\"}");
        write(nodeModules, "runner/node_modules/inner/node_modules/dep/one.js", "export {};");
        write(nodeModules, "runner/node_modules/tool/package.json", """
            {"name": "tool", "type": "module", "exports": "./tool.js", "dependencies": {"dep": "3.0.0"}}""");
        write(nodeModules, "runner/node_modules/tool/tool.js", "import 'dep';");
        write(nodeModules, "runner/node_modules/tool/node_modules/dep/package.json", "{\"name\": \"dep\", \"version\": \"3.0.0\", \"type\": \"module\", \"exports\": {\".\": null}}");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("runner"));

        assertEquals("import '/node_modules/runner/node_modules/dep/extra.js';\nimport '/node_modules/runner/node_modules/inner/inner.js';\nimport '/node_modules/runner/node_modules/tool/tool.js';",
            packages.converted().get("/node_modules/runner/index.js"));
        // inner's own copy has no dep/extra, whatever the copy below runner exports
        assertEquals("import '/node_modules/.micronaut/not-exported/node_modules/runner/node_modules/inner/node_modules/dep/extra.js';",
            packages.converted().get("/node_modules/runner/node_modules/inner/inner.js"));
        // tool's own copy exports nothing, and is the copy it imports all the same
        assertEquals("import '/node_modules/.micronaut/not-exported/node_modules/runner/node_modules/tool/node_modules/dep.js';",
            packages.converted().get("/node_modules/runner/node_modules/tool/tool.js"));
    }

    @Test
    void theNameOfThePackageASpecifierImportsFromHasItsScope() {
        assertEquals("plain", NpmPackages.packageNamed("plain"));
        assertEquals("plain", NpmPackages.packageNamed("plain/deep/file.js"));
        assertEquals("@scope/name", NpmPackages.packageNamed("@scope/name"));
        assertEquals("@scope/name", NpmPackages.packageNamed("@scope/name/node"));
    }

    @Test
    void aPackageInstalledBelowAnotherIsGivenThePackagesInstalledBesideIt() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "runner/package.json", """
            {"name": "runner", "type": "module", "exports": "./index.js", "dependencies": {"first": "^2.0.0", "plain": "^2.0.0", "second": "^2.0.0"}}""");
        write(nodeModules, "runner/index.js", "import 'first';\nimport 'plain';");
        // two packages below runner that import a third, which is installed beside them and comes after them by name:
        // one has packages below it too, and one has none
        write(nodeModules, "runner/node_modules/first/package.json", """
            {"name": "first", "type": "module", "exports": "./first.js", "dependencies": {"second": "^2.0.0", "third": "^1.0.0"}}""");
        write(nodeModules, "runner/node_modules/first/first.js", "import 'second';\nimport 'third';");
        write(nodeModules, "runner/node_modules/first/node_modules/third/package.json", "{\"name\": \"third\", \"type\": \"module\", \"exports\": \"./third.js\"}");
        write(nodeModules, "runner/node_modules/first/node_modules/third/third.js", "import 'second';");
        write(nodeModules, "runner/node_modules/plain/package.json", """
            {"name": "plain", "type": "module", "exports": "./plain.js", "dependencies": {"second": "^2.0.0"}}""");
        write(nodeModules, "runner/node_modules/plain/plain.js", "import 'second';");
        write(nodeModules, "runner/node_modules/second/package.json", "{\"name\": \"second\", \"version\": \"2.0.0\", \"type\": \"module\", \"exports\": \"./two.js\"}");
        write(nodeModules, "runner/node_modules/second/two.js", "export {};");
        write(nodeModules, "second/package.json", "{\"name\": \"second\", \"version\": \"1.0.0\", \"type\": \"module\", \"exports\": \"./one.js\"}");
        write(nodeModules, "second/one.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("runner", "second"));

        // second has its own copy at the top; first and plain are only below runner
        assertEquals(Map.of("runner", "/node_modules/runner/index.js", "second", "/node_modules/second/one.js",
            "first", "/node_modules/runner/node_modules/first/first.js", "plain", "/node_modules/runner/node_modules/plain/plain.js"), packages.imports());
        assertEquals("import '/node_modules/runner/node_modules/second/two.js';", packages.converted().get("/node_modules/runner/node_modules/plain/plain.js"));
        assertEquals("import '/node_modules/runner/node_modules/second/two.js';\nimport '/node_modules/runner/node_modules/first/node_modules/third/third.js';",
            packages.converted().get("/node_modules/runner/node_modules/first/first.js"));
        assertEquals("import '/node_modules/runner/node_modules/second/two.js';",
            packages.converted().get("/node_modules/runner/node_modules/first/node_modules/third/third.js"));
        assertEquals(List.of(), packages.leftOut());
    }

    @Test
    void aPackageThatIsALinkIsReadWhereTheLinkLeads() throws IOException {
        // as npm installs a package from a directory beside the project, and pnpm every package
        Path beside = directory.resolve("packages");
        write(beside, "words/package.json", "{\"name\": \"words\", \"type\": \"module\", \"exports\": \"./index.js\"}");
        write(beside, "words/index.js", "import { readFileSync } from 'node:fs';\nexport { count } from './lib/count.js';");
        write(beside, "words/lib/count.js", "export const count = text => text.split(' ').length;");
        Path nodeModules = Files.createDirectories(directory.resolve("node_modules"));
        Files.createSymbolicLink(nodeModules.resolve("words"), beside.resolve("words"));

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("words"));

        assertEquals(Map.of("words", "/node_modules/words/index.js"), packages.imports());
        assertEquals(List.of("/node_modules/words/index.js", "/node_modules/words/lib/count.js"), packages.files().keySet().stream().sorted().toList());
        assertEquals(List.of("words: /node_modules/words/index.js imports modules of Node.js the run time does not have (node:fs): the module fails when it is loaded"),
            packages.warnings());
        Path output = directory.resolve("classes");
        packages.writeTo(output);
        assertTrue(Files.isRegularFile(output.resolve("META-INF/micronaut/typescript/modules/node_modules/words/lib/count.js")));
    }

    @Test
    void aDirectoryWithAPackageJsonOfItsOwnSaysTheFormatOfItsFiles() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        // a package of both formats, in the CommonJS format but for a directory of modules
        write(nodeModules, "dual/package.json", """
            {"name": "dual", "main": "./dist/cjs/index.js",
             "exports": {".": {"import": "./dist/esm/index.js", "require": "./dist/cjs/index.js"}}}""");
        write(nodeModules, "dual/dist/esm/package.json", "{\"type\": \"module\"}");
        write(nodeModules, "dual/dist/esm/index.js", "export const format = 'esm';");
        write(nodeModules, "dual/dist/cjs/index.js", "exports.format = 'cjs';");
        // a package of modules, but for a directory in the CommonJS format
        write(nodeModules, "modules/package.json", "{\"name\": \"modules\", \"type\": \"module\", \"exports\": {\".\": \"./index.js\", \"./*\": \"./*\"}}");
        write(nodeModules, "modules/index.js", "export {};");
        write(nodeModules, "modules/legacy/package.json", "{}");
        write(nodeModules, "modules/legacy/old.js", "exports.old = true;");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("dual", "modules"));

        assertEquals("/node_modules/dual/dist/esm/index.js", packages.imports().get("dual"));
        assertTrue(packages.files().containsKey("/node_modules/dual/dist/esm/index.js"), packages.files().toString());
        assertFalse(packages.files().containsKey("/node_modules/dual/dist/cjs/index.js"), packages.files().toString());
        assertFalse(packages.files().containsKey("/node_modules/modules/legacy/old.js"), packages.files().toString());
        assertFalse(packages.imports().containsKey("modules/legacy/old.js"), packages.imports().toString());
    }

    @Test
    void theMainOfAPackageOfModulesMayLeaveOutItsEnding() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "ending/package.json", "{\"name\": \"ending\", \"type\": \"module\", \"main\": \"dist/index\"}");
        write(nodeModules, "ending/dist/index.js", "export {};");
        write(nodeModules, "folder/package.json", "{\"name\": \"folder\", \"type\": \"module\", \"main\": \"./lib\"}");
        write(nodeModules, "folder/lib/index.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("ending", "folder"));

        assertEquals("/node_modules/ending/dist/index.js", packages.imports().get("ending"));
        assertEquals("/node_modules/folder/lib/index.js", packages.imports().get("folder"));
        assertTrue(packages.converted().isEmpty(), packages.converted().keySet().toString());
    }

    @Test
    void aDirectoryThatIsNotNormalizedHoldsThePackages() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "esm/package.json", "{\"name\": \"esm\", \"type\": \"module\", \"exports\": \"./index.js\"}");
        write(nodeModules, "esm/index.js", "export {};");
        write(nodeModules, "cjs/package.json", "{\"name\": \"cjs\", \"main\": \"index.js\"}");
        write(nodeModules, "cjs/index.js", "exports.value = require('./other').value;");
        write(nodeModules, "cjs/other.js", "exports.value = 1;");

        NpmPackages packages = NpmPackages.read(directory.resolve("elsewhere/../node_modules"), List.of("esm", "cjs"));

        assertEquals(List.of(), packages.leftOut());
        assertEquals("/node_modules/esm/index.js", packages.imports().get("esm"));
        assertEquals("/node_modules/cjs/index.js.module.js", packages.imports().get("cjs"));
        assertTrue(packages.converted().containsKey("/node_modules/cjs/other.js"), packages.converted().keySet().toString());
    }

    @Test
    void theNameOfAnExportIsWhatItNamesWhereverANullPatternIsWritten() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "kit/package.json", """
            {"name": "kit", "type": "module",
             "exports": {"./*": null, "./open": "./dist/open.js", "./lib/*": "./dist/lib/*.js", "./lib/private/*": null}}""");
        write(nodeModules, "kit/dist/open.js", "export {};");
        write(nodeModules, "kit/dist/lib/tool.js", "export {};");
        write(nodeModules, "kit/dist/lib/private/secret.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("kit"));

        // a pattern that says more before its * than a null one is matched first, as Node.js matches it
        assertEquals(Map.of("kit/open", "/node_modules/kit/dist/open.js", "kit/lib/tool", "/node_modules/kit/dist/lib/tool.js"), packages.imports());
    }

    @Test
    void aPathIsWrittenWhereAModuleImportsAndNotWhereAStringOrACommentSaysIt() {
        String source = """
            import first from "dep";
            const text = "import other from 'dep'";
            // import "dep";
            /* from "dep" */
            const later = await import('dep');
            """;

        assertEquals("""
            import first from "/node_modules/a/node_modules/dep/index.js";
            const text = "import other from 'dep'";
            // import "dep";
            /* from "dep" */
            const later = await import('/node_modules/a/node_modules/dep/index.js');
            """, NpmPackages.withPaths(source, Map.of("dep", "/node_modules/a/node_modules/dep/index.js")));
    }

    @Test
    void aFileThatThrowsAsItRunsIsRunAgainAndAnObjectWithBracesInItHasItsNames() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "nested/package.json", "{\"name\": \"nested\", \"main\": \"index.js\"}");
        write(nodeModules, "nested/index.js", """
            module.exports = {
                plain: 1,
                options: { deep: { deeper: true }, list: [1, 2] },
                call: wrap({ a: 1 }, "}"),
                last() { return "{"; }
            };
            function wrap(value) { return value; }
            """);

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("nested"));

        String facade = packages.converted().get("/node_modules/nested/index.js.module.js");
        assertTrue(facade.contains("as call, __export1 as last, __export2 as options, __export3 as plain }"), facade);
        assertFalse(facade.contains("as deep") || facade.contains("as a,"), facade);
        String module = packages.converted().get("/node_modules/nested/index.js");
        assertTrue(module.contains("} catch (error) {\n            __module = undefined;\n            throw error;\n        }"), module);
    }

    private static void write(Path nodeModules, String path, String content) throws IOException {
        Path file = nodeModules.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
