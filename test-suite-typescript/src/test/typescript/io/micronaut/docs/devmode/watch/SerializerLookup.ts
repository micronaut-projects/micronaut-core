import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { WatchableBeanContext } from "java:io.micronaut.context";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";
import { NoSuchElementException } from "java:java.util";
import { Serializer } from "./Serializer";
// end::imports[]

@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
// tag::class[]
@Singleton
@OneObject
export class SerializerLookup {

    constructor(private readonly serializers: Serializer[], context: WatchableBeanContext) {
        context.classChanges().watch(change => {
            if (serializers.some(serializer => change.isStaleInstance(serializer))) {
                context.recreate(this); // <1>
            }
        });
    }

    serializerFor(value: any): Serializer {
        const serializer = this.serializers.find(serializer => serializer.supports(value));
        if (serializer === undefined) {
            throw new NoSuchElementException("No value present");
        }
        return serializer;
    }
}
// end::class[]
