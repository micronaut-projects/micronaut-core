import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Serializer } from "./Serializer";

@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
@Singleton
export class StringSerializer extends Serializer {

    supports(value: any): boolean {
        return typeof value === "string";
    }

    serialize(value: any): string {
        return "\"" + String(value) + "\"";
    }
}
