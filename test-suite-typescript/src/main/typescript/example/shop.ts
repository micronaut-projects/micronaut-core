import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

// What the tests of the application name in their own signatures: types of another source set

@Serdeable
export class Item {
    constructor(readonly name: string, readonly price: int) {
    }

    label(): string {
        return `${this.name} at ${this.price}`;
    }
}

@Serdeable
export class Box<T> {
    constructor(readonly content: T) {
    }
}

export interface Basket {
    owner: string;
    items: Item[];
}

export enum Size {
    SMALL = "SMALL",
    LARGE = "LARGE"
}

export class OutOfStock extends Error {
    constructor(readonly item: string) {
        super(`${item} is out of stock`);
        this.name = "OutOfStock";
    }
}

export interface Pricing {
    price(item: Item): int;
}

export const Featured = annotation(Qualifier);

export abstract class Counting {
    private count = 0;

    next(): int {
        this.count += this.step();
        return this.count;
    }

    protected abstract step(): int;
}
