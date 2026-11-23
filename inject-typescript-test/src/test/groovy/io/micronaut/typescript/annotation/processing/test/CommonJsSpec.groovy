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
 * Packages in the CommonJS format, as the run time runs what the build writes for them (BL39).
 */
class CommonJsSpec extends Specification {

    @TempDir
    Path directory

    void "a package in the CommonJS format runs as it does on Node.js"() {
        given:
        write("tools/package.json", '{"name": "tools", "main": "lib", "dependencies": {"shared": "1", "modern": "1", "old": "1"}}')
        write("tools/lib/index.js", '''\
var helper = require("./cycle");
exports.early = helper.seen;
exports.name = "tools";
exports.version = require("./data.json").version;
exports.shared = require("shared")();
exports.modern = require("modern").name;
exports.old = require("old").version;
exports.self = this === exports;
implicit = "sloppy";
exports.implicit = implicit;
try { require("fs"); } catch (e) { exports.fs = e.code; }
exports.again = require("./cycle") === helper;
exports.delete = () => "deleted";
''')
        write("tools/lib/cycle.js", 'exports.seen = "name is " + require("./index").name; exports.later = () => require("./index").name;')
        write("tools/lib/data.json", '{"version": "1.2.3"}')
        write("shared/package.json", '{"name": "shared"}')
        write("shared/index.js", 'module.exports = function shared() { return "shared"; };')
        write("modern/package.json", '{"name": "modern", "type": "module", "exports": "./index.js"}')
        write("modern/index.js", 'export const name = "modern";')
        write("old/package.json", '{"name": "old", "version": "1.0.0", "main": "one.js"}')
        write("old/one.js", 'exports.version = "top";')
        write("tools/node_modules/old/package.json", '{"name": "old", "version": "2.0.0", "main": "two.js"}')
        write("tools/node_modules/old/two.js", 'exports.version = "below";')

        expect: "the names of the package, what a cycle sees, sloppy mode, the word of JavaScript, and the package installed below"
        call('''
import tools, { name, version, delete as remove } from "tools";
import shared from "shared";
import * as old from "old";

export class Main {
    run() {
        return JSON.stringify({ name, version, removed: remove(), ...tools, shared2: shared(), top: old.version, same: tools.name === name });
    }
}
''') == '{"name":"tools","version":"1.2.3","removed":"deleted","early":"name is undefined","shared":"shared","modern":"modern","old":"below",' +
            '"self":true,"implicit":"sloppy","fs":"MODULE_NOT_FOUND","again":true,"shared2":"shared","top":"top","same":true}'
    }

    void "a package in the CommonJS format requires the modules of Node.js the run time has"() {
        given: "a package written for Node.js before classes, and one that brings a package of the name of a module of Node.js"
        write("tools/package.json", '{"name": "tools", "main": "index.js", "dependencies": {"old": "1"}}')
        write("tools/index.js", '''\
var EventEmitter = require("events");
var util = require("node:util");
var path = require("path");
var assert = require("assert");
var Buffer = require("buffer").Buffer;
function Ticker() { EventEmitter.call(this); }
util.inherits(Ticker, EventEmitter);
exports.run = function () {
    var seen = [];
    var ticker = new Ticker();
    ticker.on("tick", function (count) { seen.push(util.format("tick %d", count)); });
    ticker.emit("tick", 1);
    assert.strictEqual(seen.length, 1);
    seen.push(path.join("a", "..", "b.txt"), Buffer.from("hi").toString("hex"), ticker instanceof EventEmitter.EventEmitter);
    try { require("fs"); } catch (e) { seen.push(e.code + " " + e.message); }
    seen.push(process.env.NODE_ENV, typeof process.cwd);
    return seen;
};
''')
        write("old/package.json", '{"name": "old", "main": "index.js", "dependencies": {"util": "1"}}')
        write("old/index.js", 'exports.version = require("util").version;')
        write("util/package.json", '{"name": "util", "main": "index.js"}')
        write("util/index.js", 'exports.version = "the package";')

        expect: "the modules of the run time, the same to a module that imports them, and the package where one is installed"
        call('''
import tools from "tools";
import old from "old";
import { EventEmitter } from "node:events";

export class Main {
    run() {
        return JSON.stringify({ seen: tools.run(), same: EventEmitter === EventEmitter.EventEmitter, old: old.version });
    }
}
''') == '{"seen":["tick 1","b.txt","6869",true,"MODULE_NOT_FOUND Cannot find module \'fs\', required by /node_modules/tools/index.js: it is no package the build was ' +
            'given, and of the modules of Node.js only events, buffer, path, util and assert are there","' + (System.getenv("NODE_ENV") ?: "production") +
            '","function"],"same":true,"old":"the package"}'
    }

    private String call(String main) {
        Path classes = directory.resolve("classes")
        NpmPackages packages = NpmPackages.read(directory.resolve("node_modules"), ["tools", "old"])
        assert packages.leftOut() == []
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
