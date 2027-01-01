import { Replaces } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { ResponseStrategy } from "./ResponseStrategy";

//tag::clazz[]
@Singleton
@Replaces(ResponseStrategy)
export class CustomResponseStrategy extends ResponseStrategy {
}
//end::clazz[]
