import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

// tag::carts[]
export class Cart {
    private readonly items: string[] = [];

    add(item: string): Cart {
        this.items.push(item);
        return this;
    }

    size(): int {
        return this.items.length;
    }
}

// end::carts[]
@Requires({ property: "spec.name", value: "EventLoopsTest" })
// tag::carts[]
@Singleton
export class Carts {
    open(): Cart {
        return new Cart(); // <1>
    }

    count(cart: Cart): int { // <2>
        return cart.size();
    }
}
// end::carts[]
