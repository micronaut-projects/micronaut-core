import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { Basket, Box, Counting, Featured, Item, OutOfStock, Pricing, Size } from "./shop";

// Types of the test source set that are made of types of the application

@Serdeable
export class Offer extends Item {
    constructor(name: string, price: int, readonly discount: int) {
        super(name, price);
    }

    reduced(): int {
        return this.price - this.discount;
    }
}

@Serdeable
export class Order {
    constructor(readonly item: Item, readonly size: Size, private readonly extras: Item[]) {
    }

    describe(): string {
        return `${this.item.label()} ${this.size} +${this.extras.length}`;
    }
}

export class Discontinued extends OutOfStock {
    constructor(item: string, readonly since: int) {
        super(item);
        this.name = "Discontinued";
    }
}

export interface Gift extends Basket {
    note: string;
}

@Singleton
@Featured
export class HalfPrice implements Pricing {
    price(item: Item): int {
        return item.price / 2;
    }
}

@Singleton
export class FullPrice implements Pricing {
    price(item: Item): int {
        return item.price;
    }
}

@Singleton
export class Pairs extends Counting {
    protected step(): int {
        return 2;
    }
}

@Singleton
export class Orders {
    cheapest(items: Item[]): Item {
        return items.reduce((left, right) => left.price <= right.price ? left : right);
    }

    rename(item: Item, name: string): Item {
        return new Item(name, item.price);
    }

    labelOf(item: Item): string {
        return item.label();
    }

    basket(owner: string, items: Item[]): Basket {
        return { owner, items };
    }

    total(basket: Basket): int {
        return basket.items.reduce((sum, item) => sum + item.price, 0);
    }

    async later(item: Item): Promise<Item> {
        await Promise.resolve();
        return new Item(item.name + " later", item.price);
    }

    byName(items: Item[]): Map<string, Item> {
        return new Map(items.map((item) => [item.name, item]));
    }

    sizeOf(item: Item): Size {
        return item.price > 10 ? Size.LARGE : Size.SMALL;
    }

    gift(basket: Basket, note: string): Gift {
        return { ...basket, note };
    }

    upgrade(item: Item): Item {
        return new Offer(item.name, item.price, 1);
    }

    upgraded(items: Item[]): Item[] {
        return items.map((item) => this.upgrade(item));
    }

    counter(): Counting {
        return new Pairs();
    }

    box(item: Item): Box<Item> {
        return new Box(item);
    }

    unbox(box: Box<Item>): Item {
        return box.content;
    }

    find(name: string): Item | null {
        return name === "nothing" ? null : new Item(name, 1);
    }

    offer(item: Item, discount: int): Offer {
        return new Offer(item.name, item.price, discount);
    }

    order(item: Item): Order {
        return new Order(item, Size.SMALL, [item, item]);
    }

    refuse(name: string, gone: boolean): void {
        if (gone) {
            throw new Discontinued(name, 2020);
        }
        throw new OutOfStock(name);
    }
}
