import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Codec } from "./Codec";

@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
@Singleton
export class JsonCodec extends Codec {

    mediaType(): string {
        return "application/json";
    }
}
