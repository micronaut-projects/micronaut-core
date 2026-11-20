import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { SerializerLookup } from "./SerializerLookup";

/**
 * A bean that received {@link SerializerLookup}: recreating the lookup recreates it too.
 */
@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
@Singleton
export class Writer {

    constructor(private readonly lookup: SerializerLookup) {
    }

    getLookup(): SerializerLookup {
        return this.lookup;
    }

    write(value: any): string {
        return this.lookup.serializerFor(value).serialize(value);
    }
}
