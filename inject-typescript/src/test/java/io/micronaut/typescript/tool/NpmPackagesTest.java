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
            "old /node_modules/old/index.js.module.js"), Files.readAllLines(output.resolve(NpmPackages.IMPORTS)));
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

        // what is imported at the top, and the paths written into the modules of the packages that are given others
        assertEquals(Map.of("runner", "/node_modules/runner/index.js"), packages.imports());
        assertEquals("import joiner from '/node_modules/runner/node_modules/joiner/two.js';\nexport * from \"/node_modules/runner/node_modules/@marks/pad/pad.js\";\n"
            + "const other = import(\"other\");", packages.converted().get("/node_modules/runner/index.js"));
        assertEquals("import \"/node_modules/runner/node_modules/joiner/two.js\";", packages.converted().get("/node_modules/runner/node_modules/@marks/pad/pad.js"));
        assertTrue(packages.converted().containsKey("/node_modules/runner/node_modules/joiner/two.js"));
        assertEquals(List.of(), packages.leftOut());
    }

    @Test
    void whatFollowsAStringThatHoldsTheStartOfACommentIsRead() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "tools/package.json", "{\"name\": \"tools\", \"main\": \"index.js\"}");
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

        assertEquals(Map.of("runner", "/node_modules/runner/index.js", "second", "/node_modules/second/one.js"), packages.imports());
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

    private static void write(Path nodeModules, String path, String content) throws IOException {
        Path file = nodeModules.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
