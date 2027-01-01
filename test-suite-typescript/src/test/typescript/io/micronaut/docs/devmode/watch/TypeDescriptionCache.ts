import { WatchableBeanContext } from "java:io.micronaut.context";
import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";
import type { int, JavaClass } from "micronaut";

/**
 * A cache keyed by class, which forgets the classes a reload retires.
 */
@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
@Singleton
@OneObject
export class TypeDescriptionCache {

    private readonly cache = new Map<JavaClass, string>();

    constructor(context: WatchableBeanContext) {
        // tag::watch[]
        context.classChanges().watch(change => {
            for (const type of this.cache.keys()) {
                if (change.isStaleType(type)) {
                    this.cache.delete(type);
                }
            }
        });
        // end::watch[]
    }

    describe(type: JavaClass): string {
        let description = this.cache.get(type);
        if (description === undefined) {
            description = type.getName();
            this.cache.set(type, description);
        }
        return description;
    }

    size(): int {
        return this.cache.size;
    }
}
