import { HttpStatus } from "java:io.micronaut.http";
import { HttpStatusException } from "java:io.micronaut.http.exceptions";
import { Singleton } from "java:jakarta.inject";
import type { int, long } from "micronaut";
import { Item } from "./Item";

/**
 * An in-memory repository of the documentation examples.
 */
@Singleton
export class ItemRepository {
    private readonly items = new Map<long, Item>();
    private ids = 0;

    find(id: long): Item {
        const item = this.items.get(id);
        if (item === undefined) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, "No item " + id);
        }
        return item;
    }

    save(item: Item): Item {
        const id = item.id === 0 ? ++this.ids : item.id;
        const saved = new Item(id, item.name);
        this.items.set(id, saved);
        return saved;
    }

    async saveAsync(item: Item): Promise<Item> {
        return this.save(item);
    }

    delete(id: long): void {
        this.items.delete(id);
    }

    async countAsync(): Promise<int> {
        return this.items.size;
    }

    clear(): void {
        this.items.clear();
    }
}
