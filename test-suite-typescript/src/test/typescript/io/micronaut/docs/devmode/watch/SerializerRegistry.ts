import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { WatchableBeanContext } from "java:io.micronaut.context";
import { OneObject } from "java:io.micronaut.context.typescript";
import { BeanDefinition } from "java:io.micronaut.inject";
import { Singleton } from "java:jakarta.inject";
import type { JavaCollection } from "micronaut";
import { Serializer } from "./Serializer";
// end::imports[]

@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
// tag::class[]
@Singleton
@OneObject
export class SerializerRegistry {

    private serializers: BeanDefinition<Serializer>[] = [];

    constructor(context: WatchableBeanContext) {
        // no read of its own: the first batch is the read, and every change after it follows
        context.definitions(Serializer).watch(change => {
            this.serializers = SerializerRegistry.sort(change.current());
        });
    }

    getSerializers(): BeanDefinition<Serializer>[] {
        return this.serializers;
    }

    private static sort(definitions: JavaCollection<BeanDefinition<Serializer>>): BeanDefinition<Serializer>[] {
        const name = (definition: BeanDefinition<Serializer>) => definition.getBeanType().getName();
        return [...definitions].sort((a, b) => name(a) < name(b) ? -1 : name(a) > name(b) ? 1 : 0);
    }
}
// end::class[]
