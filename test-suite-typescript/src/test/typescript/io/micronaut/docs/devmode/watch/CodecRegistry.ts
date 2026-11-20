import { WatchableBeanContext } from "java:io.micronaut.context";
import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { BeanDefinition } from "java:io.micronaut.inject";
import { Singleton } from "java:jakarta.inject";
import { Codec } from "./Codec";

@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
@Singleton
@OneObject
export class CodecRegistry {

    private readonly codecs = new Set<BeanDefinition<Codec>>();

    constructor(context: WatchableBeanContext) {
        // tag::handlers[]
        context.definitions(Codec)
            .onAdded(definition => this.codecs.add(definition))
            .onRemoved(definition => this.codecs.delete(definition))
            .watch();
        // end::handlers[]
    }

    getCodecs(): Set<BeanDefinition<Codec>> {
        return this.codecs;
    }
}
