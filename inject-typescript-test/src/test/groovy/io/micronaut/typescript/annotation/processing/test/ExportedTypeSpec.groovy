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

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpResponse
import io.micronaut.inject.BeanDefinition
import io.micronaut.typescript.compiler.TypeScriptCompiler
import io.micronaut.typescript.compiler.TypeScriptModel

/**
 * A type is known by the file that declares it and the name it has there, however the module exports it: by a
 * modifier of its declaration, or by a statement of its own, under its name or another.
 */
class ExportedTypeSpec extends AbstractTypeScriptTypeElementSpec {

    void "a class is injected into one of another file by its type, exported with #export"() {
        given:
        ApplicationContext context = buildContext(["app/engine.ts": """
import { Singleton } from "java:jakarta.inject";

@Singleton
class Engine {
    start(): string {
        return "started";
    }
}

$export
""".toString(), "app/car.ts": """
import { Singleton } from "java:jakarta.inject";
$imports

@Singleton
export class Car {
    constructor(private readonly engine: $named) {
    }

    go(): string {
        return this.engine.start();
    }
}
""".toString()] + others)
        BeanDefinition definition = context.getBeanDefinition(context.classLoader.loadClass("app.Car"))

        expect:
        definition.constructor.arguments*.type*.name == ["app.Engine"]
        getBean(context, "app.Car").go() == "started"

        cleanup:
        context.close()

        where:
        export                         | imports                                     | named            | others
        "export { Engine };"           | 'import { Engine } from "./engine";'        | "Engine"         | [:]
        "export { Engine as Motor };"  | 'import { Motor } from "./engine";'         | "Motor"          | [:]
        "export { Engine as default }" | 'import Motor from "./engine";'             | "Motor"          | [:]
        "export default Engine;"       | 'import Engine from "./engine";'            | "Engine"         | [:]
        "export { Engine };"           | 'import * as engines from "./engine";'      | "engines.Engine" | [:]
        "export { Engine };"           | 'import { Motor } from "./index";'          | "Motor"          | ["app/index.ts": 'export { Engine as Motor } from "./engine";\n']
        "export { Engine as Motor };"  | 'import { all } from "./index";'            | "all.Motor"      | ["app/index.ts": 'export * as all from "./engine";\n']
    }

    void "what a file exports with a statement is to another what it is there"() {
        given:
        ApplicationContext context = buildContext(["parts/api/Types.ts": '''
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";

const Fast = annotation(Qualifier);

abstract class Engine {
    abstract start(): string;

    stop(): string {
        return "stopped";
    }
}

interface Wheel {
    turn(times: number): string;
}

interface Book {
    title: string;
}

enum Color {
    Red = "red",
    Green = "green"
}

type Mode = "fast" | "slow";
type Title = string;

class Response {
    constructor(readonly title: string) {
    }
}

class Stalled extends Error {
}

export { Fast, Engine, Color, Response, Stalled };
export type { Wheel, Book, Mode, Title };
''', "app/car.ts": '''
import { Singleton } from "java:jakarta.inject";
import { Color, Engine, Fast, Response, Stalled, type Book, type Mode, type Title, type Wheel } from "../parts/api/Types";

@Singleton
@Fast
export class V8 extends Engine implements Wheel {
    start(): string {
        return "started";
    }

    turn(times: number): string {
        return "turned " + times;
    }
}

@Singleton
export class Car {
    constructor(@Fast private readonly engine: Engine, private readonly wheel: Wheel) {
    }

    go(color: Color): Mode {
        return color === Color.Red ? "fast" : "slow";
    }

    manual(title: Title): Book {
        return { title };
    }

    repair(why: string): Stalled {
        return new Stalled(why);
    }

    reply(): Response | null {
        return null;
    }

    run(): string {
        return this.engine.start() + ", " + this.wheel.turn(2) + ", " + this.engine.stop();
    }
}
'''])
        Class<?> car = context.classLoader.loadClass("app.Car")
        Class<?> v8 = context.classLoader.loadClass("app.V8")
        Class<?> color = context.classLoader.loadClass("parts.api.Color")

        expect:
        v8.superclass.name == "parts.api.Engine"
        v8.interfaces*.name.contains("parts.api.Wheel")
        context.getBeanDefinition(v8).hasAnnotation("parts.api.Fast")
        car.getMethod("go", color).returnType.name == "parts.api.Mode"
        car.getMethod("manual", String).returnType.name == "parts.api.Book"
        car.getMethod("repair", String).returnType.name == "parts.api.Stalled"
        car.getMethod("reply").returnType.name == "parts.api.Response"

        and:
        getBean(context, "app.Car").run() == "started, turned 2, stopped"
        getBean(context, "app.Car").go(color.enumConstants[0]).name() == "FAST"
        getBean(context, "app.Car").manual("Emma").title == "Emma"

        cleanup:
        context.close()
    }

    void "aliases of one name that two files keep to themselves are each what their file says"() {
        when:
        TypeScriptCompiler.Result result = compiler().compile(["app/one.ts": '''
type Key = string;

export class One {
    find(key: Key): void {
    }
}
''', "app/two.ts": '''
type Key = boolean;

export class Two {
    find(key: Key): void {
    }
}
'''])

        then:
        result.modules().collectMany { it.types() }.collectEntries { [(it.name()): it.methods()[0].parameters()[0].type().name()] } == [One: "java.lang.String", Two: "boolean"]
    }

    void "a class that is named as a type of JavaScript is that class, and the type of JavaScript is what it was"() {
        when:
        TypeScriptCompiler.Result result = compiler().compile(["app/answers.ts": '''
class Response {
    constructor(readonly title: string) {
    }
}

export { Response };
''', "app/asks.ts": '''
import { Response } from "./answers";

export class Asks {
    ours(): Response {
        return new Response("ours");
    }
}

export class Fetches {
    theirs(): Response {
        return new Response("theirs");
    }

    global(): globalThis.Response {
        return new globalThis.Response("global");
    }
}
'''])
        Map<String, TypeScriptModel.Type> types = result.modules().collectMany { it.types() }.collectEntries { [(it.name()): it] }

        then:
        types["Asks"].methods()[0].returnType().name() == "app.Response"
        types["Fetches"].methods()*.returnType()*.name() == ["app.Response", HttpResponse.name]
    }

    void "a type of a source compiled before is known by its declaration too"() {
        when: "the sources compiled before are read, or their model was kept"
        Map<String, String> library = ["shop/Goods.ts": '''
class Item {
    constructor(readonly name: string) {
    }
}

class Basket {
}

export { Item as Good };
export default Basket;
''']
        TypeScriptCompiler.Result before = compiler().compile(library)
        String declarations = before.declarations().values().first()
        Map<String, String> sources = ["shop/orders.ts": '''
import Basket, { Good } from "./Goods";

export class Orders {
    add(basket: Basket, good: Good): Basket {
        return basket;
    }
}
''']
        List<TypeScriptCompiler.Result> results = [
            compiler().compile(sources, library),
            compiler().compile(sources, ["shop/Goods.d.ts": declarations], ["shop/Goods.d.ts": before.modules()[0]])
        ]

        then:
        results.every { result ->
            TypeScriptModel.Method add = result.modules()[0].types()[0].methods()[0]
            add.returnType().name() == "shop.Basket" && add.parameters()*.type()*.name() == ["shop.Basket", "shop.Item"]
        }
    }
}
