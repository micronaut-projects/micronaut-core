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
import io.micronaut.typescript.annotation.processing.test.fixture.Threads
import io.micronaut.typescript.annotation.processing.test.fixture.Untyped

import java.util.concurrent.TimeUnit

/**
 * An object of a class that is neither a bean nor data, which TypeScript creates with {@code new}. It is not
 * copied: Java is handed an object of the generated type that stands for that one JavaScript object, and calls it
 * on the event loop it lives on.
 */
class PlainClassSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Singleton } from "java:jakarta.inject";
import type { Untyped } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

export class Cart {
    private readonly items: string[] = [];

    constructor(readonly owner: string) {
    }

    add(item: string): Cart {
        this.items.push(item);
        return this;
    }

    size(): int {
        return this.items.length;
    }

    describe(): string {
        return `${this.owner}: ${this.items.join(", ")}`;
    }

    async later(): Promise<string> {
        await Promise.resolve();
        return `later ${this.describe()}`;
    }
}

class Receipt {
    constructor(private readonly cart: Cart) {
    }

    text(): string {
        return `receipt for ${this.cart.describe()}`;
    }
}

export class GiftCart extends Cart {
    describe(): string {
        return `a gift of ${super.describe()}`;
    }
}

export interface Priced {
    price(): int;
}

export class Flat implements Priced {
    price(): int {
        return 5;
    }
}

@Singleton
export class Carts {
    private last: Cart | null = null;
    private kept: Cart | null = null;

    constructor(private readonly untyped: Untyped) {
    }

    open(owner: string): Cart {
        this.last = new Cart(owner);
        return this.last;
    }

    gift(owner: string): Cart {
        return new GiftCart(owner);
    }

    isLast(cart: Cart): boolean {
        return cart === this.last;
    }

    count(cart: Cart): int {
        return cart.size();
    }

    priced(): Priced {
        return new Flat();
    }

    self(): Carts {
        return this;
    }

    typeOf(cart: Cart): string {
        return this.untyped.typeOf(cart);
    }

    typeOfSelf(): string {
        return this.untyped.typeOf(this);
    }

    both(first: string, second: string): Cart[] {
        return [new Cart(first), new GiftCart(second)];
    }

    owners(carts: Cart[]): string {
        return carts.map(cart => cart.owner).join(" and ") + (Array.isArray(carts) ? ", in an array" : "");
    }

    receipt(cart: Cart): Receipt {
        return new Receipt(cart);
    }

    frozen(): Cart {
        let cart = this.kept;
        if (cart === null) {
            cart = new Cart("frozen");
            Object.freeze(cart);
            this.kept = cart;
        }
        return cart;
    }
}
'''

    void "an object TypeScript creates reaches Java as an object that stands for it"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        context.registerSingleton(Untyped, new Untyped())
        def carts = getBean(context, "app.Carts")

        when: "a method returns an object of a class that is no bean and no data"
        def cart = carts.open("Sam")

        then: "Java has an object of the Java type of the class, and calls the one JavaScript object through it"
        cart.getClass().name == "app.Cart"
        cart.add("tea").add("milk").is(cart)
        cart.size() == 2
        cart.describe() == "Sam: tea, milk"

        and: "handed back, it is the object it was, on the loop it lives on"
        carts.isLast(cart)
        carts.count(cart) == 2

        and: "an object of a class that extends the declared one is of that class"
        carts.gift("Alex").getClass().name == "app.GiftCart"
        carts.gift("Alex").add("book").describe() == "a gift of Alex: book"

        and: "a method that declares an interface returns what implements it"
        carts.priced().price() == 5

        and: "a bean that returns itself is that bean"
        carts.self().is(carts)

        cleanup:
        context.close()
    }

    void "a list of objects crosses as a list of the Java objects that stand for them, and back as an array"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        context.registerSingleton(Untyped, new Untyped())
        def carts = getBean(context, "app.Carts")

        when:
        List both = carts.both("Sam", "Alex")

        then: "each is of the Java type of its class"
        both*.getClass()*.name == ["app.Cart", "app.GiftCart"]
        both[1].add("book").describe() == "a gift of Alex: book"

        and: "handed back, TypeScript has an array of the objects, on the loop they live on"
        (1..4).every { carts.owners(both) == "Sam and Alex, in an array" }

        cleanup:
        context.close()
    }

    void "a class its module keeps to itself, a frozen object and a call from another loop"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        context.registerSingleton(Untyped, new Untyped())
        def carts = getBean(context, "app.Carts")
        def loops = eventLoops(context).loops()

        when: "a method returns an object of a class that is not exported"
        def cart = loops.get(1).submit { carts.open("Sam").add("tea") }.get(5, TimeUnit.SECONDS)
        def receipt = carts.receipt(cart)

        then: "it is of the Java type of the class the method declares"
        receipt.getClass().name == "app.Receipt"
        receipt.text() == "receipt for Sam: tea"

        and: "an object that cannot be changed is still the same Java object each time"
        loops.get(0).submit { carts.frozen().is(carts.frozen()) }.get(5, TimeUnit.SECONDS)

        and: "another loop that asks for what arrives later is answered, on the loop of the object"
        loops.get(0).submit { cart.later() }.get(5, TimeUnit.SECONDS).toCompletableFuture().get(5, TimeUnit.SECONDS) == "later Sam: tea"

        cleanup:
        context.close()
    }

    void "TypeScript hands an object to a Java method as the Java object that stands for it"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        context.registerSingleton(Untyped, new Untyped())
        def carts = getBean(context, "app.Carts")
        def loop = eventLoops(context).loops().get(1)

        expect: "a Java method that declares no type is given the Java type of the class, and a bean as itself"
        loop.submit { [carts.typeOf(carts.open("Sam")), carts.typeOfSelf()] }.get(5, TimeUnit.SECONDS) == ["app.Cart", carts.getClass().name]

        cleanup:
        context.close()
    }

    void "an object of a class that implements a Java interface is handed to a Java method that takes the interface"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Function } from "java:java.util.function";
import type { Threads } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export interface Shout extends Function<string, string> {
}

export class Shout {
    private calls = 0;

    apply(value: string): string {
        return `${value.toUpperCase()} #${++this.calls}`;
    }
}

@Singleton
export class Callbacks {
    private readonly shout = new Shout();

    constructor(private readonly threads: Threads) {
    }

    async elsewhere(value: string): Promise<string> {
        return await this.threads.elsewhere(this.shout, value);
    }
}
''')
        context.registerSingleton(Threads, new Threads())
        def callbacks = getBean(context, "app.Callbacks")
        def loop = eventLoops(context).loops().get(0)

        expect: "Java calls it from a thread of its own, and the call is carried to the loop the object lives on"
        loop.submit { callbacks.elsewhere("sam") }.get(5, TimeUnit.SECONDS).toCompletableFuture().get(5, TimeUnit.SECONDS) == "SAM #1 called on another thread"
        loop.submit { callbacks.elsewhere("alex") }.get(5, TimeUnit.SECONDS).toCompletableFuture().get(5, TimeUnit.SECONDS) == "ALEX #2 called on another thread"

        cleanup:
        context.close()
    }

    void "an object is called on the loop it lives on, whichever loop calls it"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        context.registerSingleton(Untyped, new Untyped())
        def carts = getBean(context, "app.Carts")
        def loops = eventLoops(context).loops()

        when: "a loop creates an object"
        def cart = loops.get(1).submit { carts.open("Sam").add("tea") }.get(5, TimeUnit.SECONDS)

        then: "a thread that is no event loop reaches it on that loop, also where it is an argument"
        cart.describe() == "Sam: tea"
        (1..4).every { carts.count(cart) == 1 }

        and: "another loop that calls it waits for the loop of the object, as it waits for a function of another loop"
        loops.get(0).submit { cart.describe() }.get(5, TimeUnit.SECONDS) == "Sam: tea"

        cleanup:
        context.close()
    }

    void "a property, a parameter, a type variable and a method have a name with a dollar sign"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable, Value } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";

@Singleton
export class Engine {
    readonly $name = "V8";
}

export abstract class Repository<$T> {
    @Executable
    $save($item: $T): $T {
        return $item;
    }
}

@Singleton
export class Vehicle extends Repository<string> {
    @Inject private readonly $engine!: Engine;
    @Value("${doors:4}") protected $doors!: string;
    private $installed?: Engine;

    constructor(private readonly $given: Engine) {
        super();
    }

    @Inject
    $install($engine: Engine): void {
        this.$installed = $engine;
    }

    @Executable
    $describe($first: string, second$: string, _first: string): string {
        return [$first, second$, _first, this.$doors, this.$engine.$name, this.$given.$name, this.$installed?.$name].join(" ");
    }

    get $label(): string {
        return this.$doors;
    }

    set $label($label: string) {
        this.$doors = $label;
    }

    @Executable
    $relabel($label: string): string {
        this.$label = $label;
        return this.$label;
    }
}
''')
        def vehicle = getBean(context, "app.Vehicle")

        expect:
        vehicle.'$describe'("a", "b", "c") == "a b c 4 V8 V8 V8"
        vehicle.'$save'("d") == "d"
        vehicle.'get$label'() == "4"
        vehicle.'$relabel'("5") == "5"

        and: "the names are those of TypeScript to what reads the definition"
        getBeanDefinition(context, "app.Vehicle").getRequiredMethod('$describe', String, String, String).argumentNames as List == ['$first', 'second$', '_first']

        cleanup:
        context.close()
    }

    void "names that differ in TypeScript differ in Java, whatever stands for a character Java does not have"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Introspected
export class Entry {
    constructor(readonly $id: string, readonly _24_id: string, readonly _x24_id: string, readonly native: string, readonly native_: string,
            readonly ab: string, readonly a\u200Cb: string) {
    }
}

@Singleton
export class Names {
    @Executable
    join($id: string, _24_id: string, _x24_id: string, _x24$id: string, _: string, __: string, ab: string, a\u200Cb: string): string {
        return [$id, _24_id, _x24_id, _x24$id, _, __, ab, a\u200Cb].join(" ");
    }

    @Executable
    entry(): string {
        const entry = new Entry("a", "b", "c", "d", "e", "f", "g");
        return [entry.$id, entry._24_id, entry._x24_id, entry.native, entry.native_, entry.ab, entry.a\u200Cb].join(" ");
    }

    met\u200Chod(): string {
        return "of TypeScript alone";
    }

    method(): string {
        return "of both, and " + this.met\u200Chod();
    }
}
''')
        def names = getBean(context, "app.Names")

        expect: "each argument is given to the parameter at its place"
        names.join("a", "b", "c", "d", "e", "f", "g", "h") == "a b c d e f g h"
        getBeanDefinition(context, "app.Names").getRequiredMethod("join", *([String] * 8)).argumentNames as List == ['$id', '_24_id', '_x24_id', '_x24$id', '_', '__', 'ab', 'a\u200Cb']

        and: "and so is each property"
        names.entry() == "a b c d e f g"
        def introspection = getIntrospection(context, "app.Entry")
        def entry = introspection.instantiate("a", "b", "c", "d", "e", "f", "g")
        introspection.beanProperties.collect { it.get(entry) } == ["a", "b", "c", "d", "e", "f", "g"]

        and: "a method whose name Java would read as that of another is one of TypeScript alone"
        names.method() == "of both, and of TypeScript alone"

        cleanup:
        context.close()
    }

    void "a type parameter may have a name that Java has not for a type"() {
        given:
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

type Named<record> = record;

@Introspected
export class Box<AB, A\u200CB, record, native> {
    constructor(readonly first: AB, readonly second: A\u200CB, readonly third: record, readonly fourth: native) {
    }
}

@Singleton
export class Boxes {
    @Executable
    of<AB, A\u200CB, record extends AB, native extends string>(first: AB, second: A\u200CB, third: record, fourth: native): Box<AB, A\u200CB, record, native> {
        return new Box(first, second, third, fourth);
    }

    @Executable
    join(name: Named<string>): string {
        const box = this.of("a", "b", "c", "d");
        return [box.first, box.second, box.third, box.fourth, this.identity(name)].join(" ");
    }

    @Executable
    same<record, item extends Box<record, string, string, string>>(value: item): item {
        return value;
    }

    protected identity<native>(value: native): native {
        return value;
    }
}
''')
        def boxes = getBean(context, "app.Boxes")

        expect: "each is a type parameter of Java of its own, also in the bound of another"
        boxes.join("e") == "a b c d e"
        getBeanDefinition(context, "app.Boxes").getRequiredMethod("join", String).invoke(boxes, "e") == "a b c d e"
        def box = boxes.of("a", "b", "c", "d")
        [box.first, box.second, box.third, box.fourth] == ["a", "b", "c", "d"]
        boxes.class.getMethod("of", Object, Object, Object, String).typeParameters*.name == ["AB", "A_x200c_B", "T_record", "T_native"]
        boxes.same(box).third == "c"
        def same = boxes.class.getMethod("same", box.class).typeParameters
        same*.name == ["T_record", "T_item"]
        same[1].bounds*.typeName == ["app.Box<T_record, java.lang.String, java.lang.String, java.lang.String>"]

        cleanup:
        context.close()
    }
}
