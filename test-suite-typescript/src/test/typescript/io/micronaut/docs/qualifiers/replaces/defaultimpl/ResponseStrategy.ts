import { DefaultImplementation } from "java:io.micronaut.context.annotation";
import { DefaultResponseStrategy } from "./DefaultResponseStrategy";

//tag::clazz[]
// An abstract class where Java has an interface: an interface of TypeScript is no value
@DefaultImplementation(DefaultResponseStrategy)
export abstract class ResponseStrategy {
}
//end::clazz[]
