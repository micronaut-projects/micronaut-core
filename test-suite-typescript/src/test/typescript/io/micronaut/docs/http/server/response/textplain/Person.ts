import type { int } from "micronaut";

export class Person {
    constructor(readonly name: string, readonly age: int) {
    }

    toString(): string {
        return `Person[name=${this.name}, age=${this.age}]`;
    }
}
