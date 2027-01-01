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
import io.micronaut.typescript.compiler.TypeScriptCompiler
import io.micronaut.typescript.compiler.TypeScriptModel

/**
 * Sources that import from sources compiled before them, as the tests of an application do. The compiler reads the
 * model of those as well, so that the build knows a type of theirs for what it is. How the two source sets work
 * together at run time is tested where there are two: in the test suite.
 */
class SourceSetSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SHOP = '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Featured = annotation(Qualifier);

@Serdeable
export class Item {
    constructor(readonly name: string, readonly price: number) {
    }

    doubled() {
        return new Item(this.name, this.price * 2);
    }
}

export interface Basket {
    owner: string;
    items: Item[];
}

export type Wrapping = "plain" | "gift";

export class OutOfStock extends Error {
}
'''

    private static final String ORDERS = '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import { Basket, Featured, Item, OutOfStock, Wrapping } from "./shop";

export class Discontinued extends OutOfStock {
}

@Serdeable
export class Offer extends Item {
    constructor(name: string, price: number, readonly discount: number, private readonly instead: Item[]) {
        super(name, price);
    }
}

@Singleton
@Featured
export class Orders {
    basket(owner: string, items: Item[]): Basket {
        return { owner, items };
    }

    wrap(item: Item, wrapping: Wrapping): Wrapping {
        return wrapping;
    }
}
'''

    void "the model of the sources compiled before is read, and no JavaScript is emitted for them"() {
        when:
        TypeScriptCompiler.Result result = compiler().compile(["shop/orders.ts": ORDERS], ["shop/shop.ts": SHOP])
        Map<String, TypeScriptModel.Type> library = result.library().collectMany { it.types() }.collectEntries { [(it.qualifiedName()): it] }
        Map<String, TypeScriptModel.Type> own = result.modules().collectMany { it.types() }.collectEntries { [(it.qualifiedName()): it] }

        then: "the types of each are apart"
        own.keySet() == ["shop.Discontinued", "shop.Offer", "shop.Orders"] as Set
        library.keySet().containsAll(["shop.Item", "shop.Basket", "shop.OutOfStock", "shop.Featured"])

        and: "a type compiled before is modelled as it was there: with its decorators, and with the types it left to the compiler"
        library["shop.Item"].annotations()*.name() == ["io.micronaut.serde.annotation.Serdeable"]
        library["shop.Item"].methods().find { it.name() == "doubled" }.returnType().name() == "shop.Item"
        library["shop.Featured"].isAnnotation()

        and: "a name that refers to it is the name of its Java type"
        own["shop.Discontinued"].superclass().name() == "shop.OutOfStock"
        own["shop.Orders"].annotations()*.name() == ["jakarta.inject.Singleton", "shop.Featured"]
        own["shop.Orders"].methods()[0].returnType().name() == "shop.Basket"

        and: "only the sources being compiled become JavaScript"
        result.javaScript().keySet() == ["/shop/orders.js"] as Set
    }

    void "a type compiled before is to the sources what it was there, and nothing is written for it again"() {
        when:
        Map<String, String> sources = buildStubSources(["shop/orders.ts": ORDERS], ["shop/shop.ts": SHOP])

        then: "the Java types of the sources are written, and none of those compiled before"
        sources.keySet().containsAll(["shop.Discontinued", "shop.Offer", "shop.Orders"])
        !sources.containsKey("shop.Item")
        !sources.containsKey("shop.OutOfStock")
        !sources.containsKey("shop.Featured")

        and: "a data class extends one compiled before with its properties, and keeps one in a private field"
        sources["shop.Offer"].contains("public class Offer extends Item")
        sources["shop.Offer"].replaceAll(/\s+/, " ").contains('public Offer(@JsonProperty("name") String name, @JsonProperty("price") double price, @JsonProperty("discount") double discount, @JsonProperty("instead") List<Item> instead)')
        sources["shop.Offer"].contains("this.name = name;")
        sources["shop.Offer"].contains("protected List<Item> instead;")

        and: "an error extends one compiled before"
        sources["shop.Discontinued"].contains("public class Discontinued extends OutOfStock")

        and: "the class tells the run time which classes could not know it, and every class asks for such a class"
        sources["shop.OfferTargetTypeMapping"].contains("public Class[] extendedBefore()")
        sources["shop.OfferTargetTypeMapping"].contains("Item.class")
        sources["shop.Offer"].contains("JsConversions.laterSubclass(value, shop.Offer.class)")

        and: "a shape that only these sources name is written with them, and so is a union of string literals"
        sources["shop.Basket"].contains("public class Basket implements JsDataObject")
        sources["shop.Wrapping"].contains("public enum Wrapping implements JsEnum")
    }

    void "the two run together: data, a shape and a union of the sources compiled before, and a class that extends one of theirs"() {
        given:
        ApplicationContext context = buildContext(["shop/orders.ts": ORDERS + '''
@Singleton
export class Upgrades {
    upgrade(item: Item): Item {
        return new Offer(item.name, item.price, 1, [item]);
    }

    both(item: Item): Item[] {
        return [new Item(item.name, item.price), new Offer(item.name, item.price, 2, [item])];
    }

    describe(item: Item): string {
        return `${item instanceof Offer} ${item.doubled().price}`;
    }
}
'''], ["shop/shop.ts": SHOP], [:])
        Class<?> item = context.classLoader.loadClass("shop.Item")
        Class<?> wrapping = context.classLoader.loadClass("shop.Wrapping")
        def orders = getBean(context, "shop.Orders")
        def upgrades = getBean(context, "shop.Upgrades")
        def dune = item.newInstance("Dune", 12.0d)

        when:
        def basket = orders.basket("Sam", [dune])
        def upgraded = upgrades.upgrade(dune)
        def both = upgrades.both(dune)

        then: "a shape that only the later sources name, with data of the earlier ones"
        basket.class.name == "shop.Basket"
        basket.owner == "Sam"
        basket.items*.name == ["Dune"]

        and: "a union of string literals of the earlier sources"
        orders.wrap(dune, wrapping.GIFT).is(wrapping.GIFT)

        and: "an object of a class of the later sources where a class of the earlier ones is declared, in both directions"
        upgraded.class.name == "shop.Offer"
        upgraded.discount == 1.0d
        both*.class*.name == ["shop.Item", "shop.Offer"]
        both[1].discount == 2.0d
        upgrades.describe(upgraded) == "true 24"
        upgrades.describe(dune) == "false 24"

        cleanup:
        context?.close()
    }

    void "sources that are not compiled against the classes of those they import from are told so"() {
        when:
        buildStubSources(["shop/orders.ts": ORDERS], ["shop/shop.ts": SHOP], false)

        then:
        RuntimeException failed = thrown()
        failed.message.contains("the Java types written for those are not on the class path: ")
        failed.message.contains("shop.Item")
        failed.message.contains("Compile those sources first")
        !failed.message.contains("cannot find symbol")
    }
}
