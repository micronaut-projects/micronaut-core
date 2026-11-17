import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { Primary } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { ColorPicker } from "./ColorPicker";
// end::imports[]

@Requires({ property: "spec.name", value: "primaryspec" })
// tag::clazz[]
@Primary
@Singleton
export class Green implements ColorPicker {

    color(): string {
        return "green";
    }
}
// end::clazz[]
