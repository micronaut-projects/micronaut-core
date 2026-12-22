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

import io.micronaut.context.polyglot.PolyglotValueConverter
import io.micronaut.context.typescript.JsBean
import io.micronaut.context.typescript.JsEventLoop
import io.micronaut.context.typescript.JsEventLoopGroup
import io.micronaut.context.typescript.JsModuleFileSystem
import io.micronaut.typescript.tool.NpmPackages
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.nio.NioIoHandler
import org.graalvm.polyglot.Engine
import org.graalvm.polyglot.Value
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * What the modules of an application and of packages import from packages, as the run time finds it in what the build
 * writes, and what the build says of what there is no module for.
 */
class NpmImportsSpec extends Specification {

    @TempDir
    Path directory

    // what the build was told of the packages of the last call
    List<String> warnings

    void "a module imports by the names its package gives its own files"() {
        given: "a package that names a file, one by where it runs, those of a directory, and another package"
        write("paint/package.json", '''{"name": "paint", "type": "module", "exports": "./source/index.js", "dependencies": {"tint": "1"},
            "imports": {"#styles": "./source/styles.js", "#color": {"node": "./source/node.js", "default": "./source/web.js"}, "#internal/*": "./source/internal/*.js", "#tint": "tint"}}''')
        write("paint/source/index.js", '''\
import styles from "#styles";
import { color } from '#color';
import { deep } from "#internal/deep/one";
import tint from "#tint";
// import "#comment" is said and not done
export default [styles.red, color, deep, tint, 'from "#styles"'].join(" ");
''')
        write("paint/source/styles.js", 'export default { red: "RED" };')
        write("paint/source/node.js", 'import tty from "node:tty";\nexport const color = "node";')
        write("paint/source/web.js", 'export const color = "web";')
        write("paint/source/internal/deep/one.js", 'export const deep = "deep";')
        write("tint/package.json", '{"name": "tint", "type": "module", "exports": "./index.js"}')
        write("tint/index.js", 'export default "tint";')
        write("brush/package.json", '{"name": "brush", "main": "index.js", "imports": {"#size": {"require": "./size.js", "default": "./other.js"}}}')
        write("brush/index.js", 'exports.size = require("#size").size;')
        write("brush/size.js", 'exports.size = 3;')

        expect:
        call(["paint", "brush"], '''
import paint from "paint";
import { size } from "brush";

export class Main {
    run() {
        return paint + " " + size;
    }
}
''') == 'RED web deep tint from "#styles" 3'

        and: "a module the package does not come to for this run time is told of alone"
        warnings == ["paint: /node_modules/paint/source/node.js imports modules of Node.js the run time does not have (node:tty): the module fails when it is loaded"]
    }

    void "a file of a package that does not say what it exports is imported by its path"() {
        given:
        write("dash/package.json", '{"name": "dash", "version": "4.0.0", "main": "dash.js"}')
        write("dash/dash.js", 'exports.get = require("./get");')
        write("dash/get.js", 'module.exports = function get(o, k) { return o[k]; };')
        write("dash/fp/package.json", '{"main": "./main.js"}')
        write("dash/fp/main.js", 'exports.name = "fp";')
        write("dash/list/index.js", 'exports.name = "list";')
        write("dash/script.js", 'require("fs"); require("absent");')
        write("esdash/package.json", '{"name": "esdash", "type": "module", "main": "index.js"}')
        write("esdash/index.js", 'export default "main";')
        write("esdash/part/one.js", 'export const one = "one";')
        write("dash/both.js", 'exports.both = "js";')
        write("dash/both.mjs", 'export const both = "mjs";')
        write("dual/package.json", '{"name": "dual", "main": "index.js", "module": "index.mjs"}')
        write("dual/index.js", '')
        write("dual/index.mjs", 'export {};')
        write("dual/both.js", 'exports.both = "dual js";')
        write("dual/both.mjs", 'export const both = "dual mjs";')
        write("user/package.json", '{"name": "user", "main": "index.js", "dependencies": {"below": "1", "belowes": "1"}}')
        write("user/index.js", 'exports.name = require("below/lib/part").name + require("belowes").name;')
        write("below/package.json", '{"name": "below", "main": "index.js"}')
        write("below/index.js", '')
        write("below/lib/part.js", 'exports.name = "below";')
        write("belowes/package.json", '{"name": "belowes", "type": "module", "exports": "./index.js", "dependencies": {"below": "1"}}')
        write("belowes/index.js", 'import part from "below/lib/part.js";\nexport const name = "+" + part.name;')

        expect: "by its path with its ending and without, in the format of the main file of the package, a directory by its main file, and where a package asks for the file"
        call(["dash", "dual", "esdash", "user"], '''
import dash from "dash";
import get from "dash/get";
import again from "dash/get.js";
import { name as fp } from "dash/fp";
import { name as list } from "dash/list";
import { one } from "esdash/part/one";
import { both } from "dash/both";
import { both as bothJs } from "dash/both.js";
import { both as bothMjs } from "dash/both.mjs";
import { both as dual } from "dual/both";
import { both as dualJs } from "dual/both.js";
import { both as dualMjs } from "dual/both.mjs";
import { name } from "user";

export class Main {
    run() {
        return [get({ a: "deep" }, "a"), get === again && get === dash.get, fp, list, one, name, both, bothJs, bothMjs, dual, dualJs, dualMjs].join(" ");
    }
}
''') == 'deep true fp list one below+below js js mjs dual mjs dual js dual mjs'

        and: "nothing is said of a file that nothing asks for"
        warnings == []
    }

    void "a file in the CommonJS format requires what a package of both formats has for it"() {
        given: "packages that export a function to a file that requires them, and a module to one that imports them"
        write("both/package.json", '{"name": "both", "exports": {".": {"import": "./index.mjs", "require": "./index.cjs"}, "./sub/*": {"import": "./sub/*.mjs", "require": "./sub/*.cjs"}}}')
        write("both/index.mjs", 'export default function both() { return "module"; }')
        write("both/index.cjs", 'module.exports = function both() { return "file"; };')
        write("both/sub/one.mjs", 'export default "module one";')
        write("both/sub/one.cjs", 'module.exports = "file one";')
        write("older/package.json", '{"name": "older", "main": "./index.js", "module": "./index.mjs"}')
        write("older/index.mjs", 'export default function older() { return "older module"; }')
        write("older/index.js", 'module.exports = function older() { return "older file"; };')
        write("shared/package.json", '{"name": "shared", "main": "./index.js", "module": "./index.mjs"}')
        write("shared/index.mjs", 'export class Shared {}')
        write("shared/index.js", 'exports.Shared = class Shared {};')
        write("user/package.json", '{"name": "user", "main": "index.js", "dependencies": {"both": "1", "older": "1", "shared": "1"}}')
        write("user/index.js", '''\
exports.names = function () { return [require("both")(), require("both/sub/one"), require("older")()].join(", "); };
exports.Shared = require("shared").Shared;
''')

        expect: "each its own, and one copy of a package whose module has the names of its file"
        call(["user", "both", "older", "shared"], '''
import both from "both";
import one from "both/sub/one";
import { Shared } from "shared";
import user from "user";

export class Main {
    run() {
        return [both(), one, user.names(), Shared === user.Shared].join(", ");
    }
}
''') == 'module, module one, file, file one, older file, true'
    }

    void "a file in the CommonJS format requires another package by a name of its own package as it does by the name of that one"() {
        given: "packages of both formats, one at the top and one installed below, and a package that has names of its own for them"
        write("dual/package.json", '{"name": "dual", "exports": {".": {"import": "./index.mjs", "require": "./index.cjs"}, "./sub/*": {"import": "./sub/*.mjs", "require": "./sub/*.cjs"}}}')
        write("dual/index.mjs", 'export default function dual() { return "module"; }')
        write("dual/index.cjs", 'module.exports = function dual() { return "file"; };')
        write("dual/sub/one.mjs", 'export default "module one";')
        write("dual/sub/one.cjs", 'module.exports = "file one";')
        write("user/package.json", '''{"name": "user", "main": "index.js", "module": "index.mjs", "dependencies": {"dual": "1", "below": "1"},
 "imports": {"#impl": "dual", "#sub/*": "dual/sub/*", "#below": "below", "#each": {"import": "./each.mjs", "require": "dual"}, "#round": "#round"}}''')
        write("user/index.js", '''\
exports.names = function () { return [require("dual")(), require("#impl")(), require("#sub/one"), require("#below")(), require("#each")(), require("#impl") === require("dual")].join(", "); };
exports.round = function () { return require("#round"); };
''')
        write("user/index.mjs", 'import impl from "#impl";\nimport one from "#sub/one";\nimport below from "#below";\nimport user from "./index.js";\nexport const names = [impl(), one, below()].join(", ");\nexport default user;')
        write("user/node_modules/below/package.json", '{"name": "below", "exports": {"import": "./index.mjs", "require": "./index.cjs"}}')
        write("user/node_modules/below/index.mjs", 'export default () => "module below";')
        write("user/node_modules/below/index.cjs", 'module.exports = () => "file below";')

        expect: "the file is given what the other package has for a file, and the module what it has for a module"
        call(["user", "dual"], '''
import user, { names } from "user";

export class Main {
    run() {
        return names + " / " + user.names();
    }
}
''') == 'module, module one, module below / file, file, file one, file below, file, true'
    }

    void "a module imports a file in the CommonJS format, and data, of its own package"() {
        given: "a module that hands on the file beside it, and one that imports data"
        write("wrap/package.json", '{"name": "wrap", "exports": {"import": "./lib/wrap.mjs", "require": "./lib/wrap.js"}, "dependencies": {"user": "1"}}')
        write("wrap/lib/wrap.js", 'exports.parse = function () { return "parsed"; };')
        write("wrap/lib/wrap.mjs", 'import wrap from "./wrap.js";\nexport default wrap;\nexport const parse = wrap.parse;')
        write("user/package.json", '{"name": "user", "main": "index.js", "dependencies": {"wrap": "1"}}')
        write("user/index.js", 'exports.parse = require("wrap").parse;')
        write("table/package.json", '{"name": "table", "type": "module", "exports": "./index.js"}')
        write("table/index.js", 'import data from "./data.json" with { type: "json" };\nexport default data.rows;')
        write("table/data.json", '{"rows": 7}')

        expect: "and there is one copy of the file, whoever asks for it"
        call(["wrap", "table", "user"], '''
import wrap, { parse } from "wrap";
import rows from "table";
import user from "user";

export class Main {
    run() {
        return [parse(), parse === wrap.parse && parse === user.parse, rows].join(" ");
    }
}
''') == 'parsed true 7'
        warnings == []
    }

    void "a package of modules has a file in the CommonJS format among what it exports"() {
        given:
        write("mixed/package.json", '{"name": "mixed", "exports": {".": "./index.mjs", "./plugin": "./plugin.cjs", "./package.json": "./package.json"}}')
        write("mixed/index.mjs", 'export default "root";')
        write("mixed/plugin.cjs", 'module.exports = { name: "plugin" };')

        expect:
        call(["mixed"], '''
import mixed from "mixed";
import plugin, { name } from "mixed/plugin";

export class Main {
    run() {
        return [mixed, name, plugin.name].join(" ");
    }
}
''') == 'root plugin plugin'
        warnings == []
    }

    void "the build is told of what the modules that are loaded import and there is no module for"() {
        given: "a package whose modules import a file that is not there, and a package that nobody asked for"
        write("gaps/package.json", '{"name": "gaps", "type": "module", "exports": {".": "./index.js"}, "peerDependencies": {"peer": "1"}}')
        write("gaps/index.js", '''\
import { lost } from "./lost.js";
import peer from "peer";
import { there } from "./there.js";
import { Singleton } from "java:jakarta.inject";
import { ref } from "micronaut";
import { EventEmitter } from "node:events";
export const later = () => import("#nowhere");
// import comment from "./comment.js";
export const text = 'import text from "./text.js"';
''')
        write("gaps/there.js", 'import "peer/style.css";\nexport const there = 1;')
        write("gaps/unused.js", 'import { gone } from "./gone.js";')
        write("holes/package.json", '{"name": "holes", "main": "index.js"}')
        write("holes/index.js", '''\
var lost = require("./lost");
try { require("optional"); } catch (e) { exports.optional = e.code; }
''')
        write("holes/unused.js", 'require("./gone");')

        when:
        NpmPackages packages = NpmPackages.read(directory.resolve("node_modules"), ["gaps", "holes"])

        then: "each module once, with what fails and when, and not a module nobody loads"
        packages.warnings() == [
            "holes: /node_modules/holes/index.js requires ./lost, which there is no module for: the file fails when it runs",
            "holes: /node_modules/holes/index.js requires in a block or after a condition optional, which there is no module for: such a call fails if the file makes it",
            "gaps: /node_modules/gaps/index.js imports ./lost.js, peer, which there is no module for: the module fails when it is loaded",
            "gaps: /node_modules/gaps/index.js imports with import() #nowhere, which there is no module for: such an import fails if the module makes it",
            "gaps: /node_modules/gaps/there.js imports peer/style.css, which there is no module for: the module fails when it is loaded"]
    }

    private String call(List<String> names, String main) {
        Path classes = directory.resolve("classes")
        NpmPackages packages = NpmPackages.read(directory.resolve("node_modules"), names)
        assert packages.leftOut() == []
        warnings = packages.warnings()
        packages.writeTo(classes)
        Path module = classes.resolve("META-INF/micronaut/typescript/modules/app/main.js")
        Files.createDirectories(module.parent)
        Files.writeString(module, main)
        Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build()
        def netty = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory())
        def loader = new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
        def group = JsEventLoopGroup.create(engine, netty, JsModuleFileSystem.ofClassPath(loader), JsEventLoop.hostAccess([]), null)
        try {
            return new JsBean(group, "/app/main.js", "Main").call("run", { Value value -> value.asString() } as PolyglotValueConverter)
        } finally {
            group.close()
            netty.shutdownGracefully()
            engine.close()
        }
    }

    private void write(String path, String text) {
        Path file = directory.resolve("node_modules").resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }
}
