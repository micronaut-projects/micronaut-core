import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { Singleton } from "java:jakarta.inject";
import { ColorPicker } from "./ColorPicker";
// end::imports[]

@Requires({ property: "spec.name", value: "primaryspec" })
// tag::clazz[]
@Singleton
export class Blue implements ColorPicker {

    color(): string {
        return "blue";
    }
}
// end::clazz[]
