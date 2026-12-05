import { Singleton } from "java:jakarta.inject";
import { ResponseStrategy } from "./ResponseStrategy";

//tag::clazz[]
@Singleton
export class DefaultResponseStrategy extends ResponseStrategy {
}
//end::clazz[]
