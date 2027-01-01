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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsModulePatchTest {

    private static final PolyglotValueConverter<Integer> INT = Value::asInt;
    private static final PolyglotValueConverter<String> STRING = Value::asString;
    private static final PolyglotValueConverter<Boolean> BOOLEAN = Value::asBoolean;
    private static final String PATH = "/app/shelf.js";

    // a module as the compiler emits one: a class that extends another, with a field, a constructor, methods, an
    // accessor and a static method, a function and a variable of the module
    private static final String SHELF = """
        import { label } from "./labels";
        let created = 0;
        function decorate(text) {
            return "<" + text + ">";
        }
        export class Base {
            describe() {
                return "base";
            }
        }
        export class Shelf extends Base {
            count = 0;
            constructor() {
                super();
                created++;
            }
            describe() {
                return decorate(label("shelf")) + " " + super.describe();
            }
            add() {
                return ++this.count;
            }
            get size() {
                return this.count;
            }
            sizeText() {
                return "size " + this.size;
            }
            static made() {
                return created;
            }
            self() {
                return this instanceof Shelf && new Shelf() instanceof Shelf;
            }
            trace() {
                try {
                    throw new Error("no room");
                } catch (e) {
                    return e.stack;
                }
            }
        }
        """;

    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;
    private JsModuleFileSystem modules;

    private void start(int loops, String source) {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        netty = new MultiThreadIoEventLoopGroup(loops, NioIoHandler.newFactory());
        modules = new JsModuleFileSystem().patchable()
            .module(PATH, source)
            .module("/app/labels.js", "export function label(name) { return name.toUpperCase(); }");
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null);
    }

    @AfterEach
    void stop() throws Exception {
        if (group != null) {
            group.close();
            netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
            engine.close();
        }
    }

    // Gives the contexts the module as it is now, as the reloader of a development mode does
    private void patch(String now) {
        String was = modules.loaded(PATH);
        String script = JsModulePatch.script(PATH, was, now);
        modules.replace(PATH, now);
        if (script != null) {
            // a context that has not evaluated the module yet reads it as it is now when it does
            group.onEveryLoop(loop -> loop.patchModule(PATH, script)).join();
        }
    }

    @Test
    void theMethodsOfAClassAndAFunctionOfTheModuleAreGivenToTheRunningModule() {
        start(1, SHELF);
        JsBean shelf = new JsBean(group, PATH, "Shelf");
        assertEquals("<SHELF> base", shelf.call("describe", STRING));
        assertEquals(1, shelf.call("add", INT));
        assertEquals("size 1", shelf.call("sizeText", STRING));

        patch(SHELF
            .replace("return \"<\" + text + \">\";", "return \"[\" + text + \"]\";")
            .replace("return decorate(label(\"shelf\")) + \" \" + super.describe();", "// with its own name\n        return decorate(label(\"shelf\")) + \" of \" + super.describe() + \"!\";")
            .replace("return ++this.count;", "this.count += 2;\n        return this.count;")
            .replace("return this.count;\n    }\n    sizeText", "return this.count * 10;\n    }\n    sizeText")
            .replace("return created;", "return \"made \" + created;"));

        // the function, the method that calls it and what it calls of the class it extends
        assertEquals("[SHELF] of base!", shelf.call("describe", STRING));
        // the object is the one that was there, with what it held
        assertEquals(3, shelf.call("add", INT));
        // an accessor, read by a method that did not change
        assertEquals("size 30", shelf.call("sizeText", STRING));
        // the class is the one that was there: an object of it is one, and so is a new one
        assertEquals(true, shelf.call("self", BOOLEAN));
        // a static method, and the variable of the module, which counted the objects before the patch too
        assertEquals("made 2", group.statics(PATH, "Shelf").call("made", STRING));
    }

    @Test
    void anErrorOfAPatchedMethodNamesTheModuleAndTheLineItHasNow() {
        start(1, SHELF);
        JsBean shelf = new JsBean(group, PATH, "Shelf");
        String before = shelf.call("trace", STRING);
        assertTrue(before.contains("/app/shelf.js:37:"), before);

        // two lines more above the method, and one in it
        patch(SHELF
            .replace("return ++this.count;", "this.count += 1;\n        // counted\n        return this.count;")
            .replace("throw new Error(\"no room\");", "const reason = \"no room at all\";\n            throw new Error(reason);"));

        String after = shelf.call("trace", STRING);
        assertTrue(after.contains("no room at all"), after);
        assertTrue(after.contains("/app/shelf.js:40:"), after);
        assertFalse(after.contains("eval"), after);
    }

    @Test
    void everyLoopIsPatchedAndAContextThatEvaluatesTheModuleLaterReadsItAsItIsNow() {
        start(3, SHELF);
        JsBean shelf = new JsBean(group, PATH, "Shelf");
        for (int i = 0; i < 6; i++) {
            assertEquals("<SHELF> base", shelf.call("describe", STRING));
        }

        String now = SHELF.replace("return \"<\" + text + \">\";", "return \"{\" + text + \"}\";");
        patch(now);

        for (int i = 0; i < 6; i++) {
            assertEquals("{SHELF} base", shelf.call("describe", STRING));
        }
        // what a context is given from now on, with what hands over its scope
        assertEquals(now, modules.loaded(PATH));
        // and a second patch starts from the first
        patch(now.replace("return \"base\";", "return \"bottom\";"));
        assertEquals("{SHELF} bottom", shelf.call("describe", STRING));
    }

    @Test
    void aContextThatEvaluatesTheModuleAfterAPatchReadsItAsItIsNow() {
        start(3, SHELF);
        JsBean shelf = new JsBean(group, PATH, "Shelf");
        // one loop has evaluated the module, and the others have not
        assertEquals("<SHELF> base", shelf.call("describe", STRING));

        patch(SHELF.replace("return \"<\" + text + \">\";", "return \"(\" + text + \")\";"));

        for (int i = 0; i < 9; i++) {
            assertEquals("(SHELF) base", shelf.call("describe", STRING));
        }
        // and what it evaluated can be patched in its turn
        patch(modules.loaded(PATH).replace("return \"base\";", "return \"floor\";"));
        for (int i = 0; i < 9; i++) {
            assertEquals("(SHELF) floor", shelf.call("describe", STRING));
        }
    }

    @Test
    void aMethodTheRunTimeCallsOnEveryLoopIsPatchedWhereItIsKept() {
        // as the build writes it for a method marked @EveryLoop: the method is kept beside what calls it on every loop
        String module = """
            export class Cache {
                size = 3;
                clear() {
                    return "cleared " + this.size;
                }
                static reset() {
                    return "reset";
                }
            }
            typeof __micronautEveryLoop === "function" && __micronautEveryLoop(Cache.prototype, ["clear"], Cache, [], "/app/shelf.js", "Cache");
            """;
        start(2, module);
        JsBean cache = new JsBean(group, PATH, "Cache");
        assertEquals("cleared 3", cache.call("clear", STRING));

        patch(module.replace("return \"cleared \" + this.size;", "return \"emptied \" + this.size;").replace("return \"reset\";", "return \"reset again\";"));

        for (int i = 0; i < 4; i++) {
            assertEquals("emptied 3", cache.call("clear", STRING));
        }
        assertEquals("reset again", group.statics(PATH, "Cache").call("reset", STRING));
        // what calls the method on every loop is still what the class has under its name
        assertEquals(true, group.first().submit(() -> group.first().importModule(PATH).getMember("Cache").getMember("prototype")
            .hasMember(JsEventLoop.EVERY_LOOP_PREFIX + "clear")).join());
    }

    @Test
    void aPatchedMethodReadsTheNamesOfItsModuleAndNoneOfThePatch() {
        // a module may name anything of its own a dollar, and a patched method reads that
        String prices = """
            const $ = (amount) => "$" + amount;
            const script = "of the module";
            export class Price {
                show(amount) {
                    return $(amount);
                }
                names() {
                    return typeof $ + " " + script;
                }
            }
            """;
        start(2, prices);
        JsBean price = new JsBean(group, PATH, "Price");
        assertEquals("$5", price.call("show", STRING, 5));

        patch(prices.replace("return $(amount);", "return $(amount) + \"!\";").replace("return typeof $ + \" \" + script;", "return typeof $ + \" \" + script + \".\";"));

        for (int i = 0; i < 4; i++) {
            assertEquals("$5!", price.call("show", STRING, 5));
            assertEquals("function of the module.", price.call("names", STRING));
        }
    }

    @Test
    void theModuleOfAnNpmPackageDoesNotHandOverItsScope() {
        String module = """
            import { one } from "/node_modules/pack/index.js";
            export class Uses {
                one() {
                    return one();
                }
            }
            """;
        start(1, module);
        modules.module("/node_modules/pack/index.js", "export function one() { return 1; }");
        assertEquals(1, new JsBean(group, PATH, "Uses").call("one", INT));

        // the module of the application can be given a script, and the one of the package cannot
        assertEquals(true, group.first().submit(() -> group.first().patchModule(PATH, "1")).join());
        assertEquals(false, group.first().submit(() -> group.first().patchModule("/node_modules/pack/index.js", "1")).join());
    }

    @Test
    void aClassThatExtendsNullIsPatched() {
        String module = """
            export class Bare extends null {
                static made() {
                    return "made";
                }
            }
            """;
        start(1, module);
        assertEquals("made", group.statics(PATH, "Bare").call("made", STRING));

        patch(module.replace("return \"made\";", "return \"made again\";"));

        assertEquals("made again", group.statics(PATH, "Bare").call("made", STRING));
    }

    @Test
    void aSlashDividesAfterAPropertyAndStartsAnExpressionAfterACondition() {
        String module = """
            export class Sums {
                half(range) {
                    return range.in / 2 + range.of / 2 + (range?.delete / 2) + range.return / 2;
                }
                digits(text, ok) {
                    if (ok) /a'b{/.test(text);
                    while (false) /}/.test(text);
                    for (const part of [text]) /\\(/.test(part);
                    for await (const part of [text]) /`/.test(part);
                    return Symbol.for("a") ? text.length / 2 : (text.length) / 4 + [...text].length / 2;
                }
                last() {
                    return 1;
                }
            }
            export function after() {
                return 2;
            }
            """;

        List<JsModuleScan.Item> items = JsModuleScan.items(module);

        assertEquals(List.of("Sums", "after"), items.stream().map(JsModuleScan.Item::name).toList());
        assertEquals(List.of(" half", " digits", " last"), items.get(0).members().stream().map(JsModuleScan.Member::signature).toList());
        // and an edit of the method after them is one of that method
        String script = JsModulePatch.script(PATH, module, module.replace("return 1;", "return 3;"));
        assertNotNull(script);
        assertTrue(script.contains("return 3;"), script);
    }

    @Test
    void aConstructorNamedByAStringIsTheConstructor() {
        String module = """
            export class Named {
                'constructor'() {
                    this.size = 1;
                }
                get() {
                    return this.size;
                }
            }
            """;
        List<JsModuleScan.Member> members = JsModuleScan.items(module).get(0).members();
        assertTrue(members.get(0).isConstructor());
        assertFalse(members.get(1).isConstructor());
        assertTrue(JsModuleScan.items(module.replace("'constructor'", "\"constructor\"")).get(0).members().get(0).isConstructor());
        // the objects that exist were created by it: an edit of it is no edit of a method
        JsModulePatch.Refused refused = assertThrows(JsModulePatch.Refused.class, () -> JsModulePatch.script(PATH, module, module.replace("this.size = 1;", "this.size = 2;")));
        assertTrue(refused.getMessage().contains("constructor"), refused.getMessage());
    }

    @Test
    void aMethodWhoseNameIsEvaluatedIsRefusedAndOneNamedByAValueIsNot() {
        String module = """
            const KEY = Symbol("key");
            let count = 0;
            export class Keyed {
                [KEY]() {
                    return 1;
                }
                [Symbol.iterator]() {
                    return [][Symbol.iterator]();
                }
                ["plain" + 1]() {
                    return 1;
                }
                NAME() {
                    return 1;
                }
            }
            """;
        assertNotNull(JsModulePatch.script(PATH, module, module.replace("return 1;\n    }\n    [Symbol", "return 2;\n    }\n    [Symbol")));
        for (String name : List.of("[Symbol(\"other\")]", "[count++]", "[count = 1]", "[`name${count}`]")) {
            String evaluated = module.replace("NAME", name);
            JsModulePatch.Refused refused = assertThrows(JsModulePatch.Refused.class, () -> JsModulePatch.script(PATH, evaluated, evaluated.replace("return [][Symbol.iterator]();", "return [1][Symbol.iterator]();")), name);
            assertTrue(refused.getMessage().contains("evaluated"), refused.getMessage());
        }
    }

    @Test
    void theReloaderTakesModulesAndWhatChangesWithThemAndNothingElse() {
        String module = "META-INF/micronaut/typescript/modules/app/shelf.js";
        assertEquals("/app/shelf.js", JsInPlaceReloader.modulePath(module));
        assertNull(JsInPlaceReloader.modulePath(module + ".lines"));
        // the lines of the source of a module, which are read again whether the module changed or not
        assertEquals("/app/shelf.js", JsInPlaceReloader.linesOf(module + ".lines"));
        assertNull(JsInPlaceReloader.linesOf(module));
        assertNull(JsInPlaceReloader.linesOf("app/shelf.js.lines"));
        assertNull(JsInPlaceReloader.modulePath("META-INF/micronaut/typescript/java.imports"));
        assertNull(JsInPlaceReloader.modulePath("app/shelf.js"));
    }

    @Test
    void anEditThatChangesNoMethodAndNoFunctionNeedsNoScript() {
        assertNull(JsModulePatch.script(PATH, SHELF, SHELF.replace("let created = 0;", "// how many there are\nlet created = 0;").replace("    add() {", "    // one more\n    add() {")));
    }

    @Test
    void theScriptHasEachMethodOnItsLineAndNothingElseOfTheModule() {
        String now = SHELF.replace("return ++this.count;", "return this.count += 5;");
        String script = JsModulePatch.script(PATH, SHELF, now);
        String[] lines = script.split("\n", -1);
        String[] source = now.split("\n", -1);

        assertEquals("__micronautPatchClass(Shelf, class extends __micronautPatchBase(Shelf) {", lines[10].strip());
        assertEquals("    add() {", lines[19]);
        assertEquals(source[20], lines[20]);
        assertEquals("    describe() {", lines[16]);
        // no field, no constructor, and nothing of the class that did not change or of the module
        assertFalse(script.contains("count = 0"), script);
        assertFalse(script.contains("constructor"), script);
        assertFalse(script.replace("return created;", "").contains("created"), script);
        assertFalse(script.contains("import"), script);
        assertFalse(script.contains("return \"base\""), script);
        assertEquals("//# sourceURL=/app/shelf.js", lines[lines.length - 1]);
    }

    @Test
    void whatIsMoreThanWhatMethodsAndFunctionsDoIsRefused() {
        assertRefused("outside the classes and the functions", SHELF.replace("let created = 0;", "let created = 1;"));
        assertRefused("outside the classes and the functions", SHELF.replace("import { label } from \"./labels\";", "import { label } from \"./labels.js\";"));
        assertRefused("the constructor, a field or a static block of the class Shelf", SHELF.replace("count = 0;", "count = 10;"));
        assertRefused("the constructor, a field or a static block of the class Shelf", SHELF.replace("created++;", "created += 2;"));
        assertRefused("what the class Shelf of /app/shelf.js extends", SHELF.replace("class Shelf extends Base", "class Shelf extends Object"));
        assertRefused("has other methods than it had", SHELF.replace("    add() {", "    remove() {\n        return --this.count;\n    }\n    add() {"));
        assertRefused("has other methods than it had", SHELF.replace("static made()", "made()"));
        assertRefused("declares other classes or functions", SHELF + "function more() {\n    return 1;\n}\n");
        assertRefused("declares other classes or functions", SHELF.replace("function decorate(text)", "function adorn(text)").replace("decorate(label", "adorn(label"));
        assertRefused("could not be read", SHELF.replace("return ++this.count;", "return ++this.count; }"));
        // what a module exports is read as it is linked
        assertRefused("how /app/shelf.js exports the function decorate changed", SHELF.replace("function decorate(text)", "export function decorate(text)"));
        assertRefused("how /app/shelf.js exports the function decorate changed", SHELF.replace("function decorate(text)", "export default function decorate(text)"));
    }

    @Test
    void aClassWithPrivateNamesOrDecoratedMembersIsRefused() {
        String secret = """
            export class Vault {
                #code = 1;
                open() {
                    return this.#code;
                }
            }
            """;
        JsModulePatch.Refused privateNames = assertThrows(JsModulePatch.Refused.class, () -> JsModulePatch.script(PATH, secret, secret.replace("return this.#code;", "return this.#code + 1;")));
        assertTrue(privateNames.getMessage().contains("private names"), privateNames.getMessage());

        String decorated = """
            export class Audited {
                run() {
                    return 1;
                }
            }
            __decorate([logged], Audited.prototype, "run", null);
            """;
        JsModulePatch.Refused wrapped = assertThrows(JsModulePatch.Refused.class, () -> JsModulePatch.script(PATH, decorated, decorated.replace("return 1;", "return 2;")));
        assertTrue(wrapped.getMessage().contains("decorator"), wrapped.getMessage());
    }

    @Test
    void whatLooksLikeCodeInsideStringsTemplatesExpressionsAndCommentsIsRead() {
        String tricky = """
            const pattern = /[}"'`/]+\\}/g;
            const half = 10 / 2, text = "} class Not {", other = '{ // not a comment';
            // class Commented { method() {} }
            /* function commented() { */
            const shape = class Inner { m() { return 1; } };
            const made = `a ${[1, 2].map((n) => `${n}}`).join("}")} b { ${half / 2}`;
            export default async function* walk(items = [], { deep = false } = {}) {
                for (const item of items) {
                    yield /\\d+/.test(item) ? item : `${item}`;
                }
            }
            export class Tricky extends mixin(Base, { option: `}` }) {
                static #count = 0;
                static {
                    Tricky.ready = true;
                }
                get = 1;
                static = "} static";
                handler = (event) => {
                    return { event };
                };
                ["computed" + 1]() {
                    return 1 / 2 / 3;
                }
                static async *get() {
                }
                set value(next) {
                    this.kept = next;
                }
                last() {
                    return half++ / 2;
                }
                open = {}
            }
            export function plain() {
                return "}";
            }
            """;

        List<JsModuleScan.Item> items = JsModuleScan.items(tricky);

        assertEquals(List.of("walk", "Tricky", "plain"), items.stream().map(JsModuleScan.Item::name).toList());
        assertFalse(items.get(0).isClass());
        assertEquals("export default async function* walk", tricky.substring(items.get(0).start(), items.get(0).start() + 35));
        assertEquals("async function* walk", tricky.substring(items.get(0).body(), items.get(0).body() + 20));
        JsModuleScan.Item type = items.get(1);
        assertTrue(type.isClass());
        assertTrue(type.privateNames());
        assertEquals('{', tricky.charAt(type.body()));
        assertEquals("export class Tricky extends mixin(Base, { option: `}` }) ", tricky.substring(type.start(), type.body()));
        assertEquals(List.of(" static #count", "static {}", " get", " static", " handler", " [ \"computed\" + 1 ]", " static async * get", " set value", " last", " open"),
            type.members().stream().map(JsModuleScan.Member::signature).toList());
        assertEquals(List.of(false, false, false, false, false, true, true, true, true, false), type.members().stream().map(JsModuleScan.Member::method).toList());
        assertEquals("open = {}", tricky.substring(type.members().get(9).start(), type.members().get(9).end()));
        assertTrue(tricky.substring(type.members().get(8).start(), type.members().get(8).end()).endsWith("half++ / 2;\n    }"));
        assertEquals("export function plain() {\n    return \"}\";\n}", tricky.substring(items.get(2).start(), items.get(2).end()));
    }

    @Test
    void theCommentThatNamesTheSourceMapOfAModuleStaysItsLastLine() throws IOException {
        JsModuleFileSystem patchable = new JsModuleFileSystem().patchable()
            .module("/app/mapped.js", "export const one = 1;\n//# sourceMappingURL=data:application/json;base64,e30=\n")
            .module("/app/plain.js", "export const two = 2;\n")
            // a comment of that kind that is not the last line is a line of the module as any other
            .module("/app/early.js", "//# sourceMappingURL=early.js.map\nexport const three = 3;\n");

        List<String> mapped = served(patchable, "/app/mapped.js");
        // a debugger reads the comment where nothing but a comment follows it: what patches the module is before it
        assertEquals("export const one = 1;", mapped.get(0));
        assertTrue(mapped.get(mapped.size() - 1).startsWith("//# sourceMappingURL=data:application/json;base64,"), mapped.toString());
        assertEquals(1, mapped.stream().filter(line -> line.startsWith(JsModuleFileSystem.MODULE_FUNCTION + "(")).count());
        // and no line of the module is another than it was
        assertEquals(List.of("export const one = 1;", "", JsModuleFileSystem.MODULE_FUNCTION + "(\"/app/mapped.js\", () => eval(" + JsModuleFileSystem.MODULE_FUNCTION + ".script));",
            "//# sourceMappingURL=data:application/json;base64,e30="), mapped);

        List<String> plain = served(patchable, "/app/plain.js");
        assertTrue(plain.get(plain.size() - 1).startsWith(JsModuleFileSystem.MODULE_FUNCTION + "("), plain.toString());
        List<String> early = served(patchable, "/app/early.js");
        assertEquals("//# sourceMappingURL=early.js.map", early.get(0));
        assertTrue(early.get(early.size() - 1).startsWith(JsModuleFileSystem.MODULE_FUNCTION + "("), early.toString());

        // a module that is not patched is served as it is
        assertEquals(List.of("export const one = 1;", "//# sourceMappingURL=data:application/json;base64,e30="),
            served(new JsModuleFileSystem().module("/app/mapped.js", "export const one = 1;\n//# sourceMappingURL=data:application/json;base64,e30=\n"), "/app/mapped.js"));
    }

    private static List<String> served(JsModuleFileSystem modules, String path) throws IOException {
        try (SeekableByteChannel channel = modules.newByteChannel(modules.parsePath(path), Set.of(StandardOpenOption.READ))) {
            ByteBuffer bytes = ByteBuffer.allocate((int) channel.size());
            while (bytes.hasRemaining() && channel.read(bytes) >= 0) {
                // until the module is read
            }
            return List.of(new String(bytes.array(), 0, bytes.position(), StandardCharsets.UTF_8).stripTrailing().split("\n"));
        }
    }

    private static void assertRefused(String reason, String now) {
        JsModulePatch.Refused refused = assertThrows(JsModulePatch.Refused.class, () -> JsModulePatch.script(PATH, SHELF, now));
        assertTrue(refused.getMessage().contains(reason), refused.getMessage());
    }
}
