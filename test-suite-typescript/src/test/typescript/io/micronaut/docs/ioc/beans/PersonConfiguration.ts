// tag::class[]
import { Introspected } from "java:io.micronaut.core.annotation";
import { Person } from "./Person";

@Introspected({ classes: Person })
export class PersonConfiguration {
}
// end::class[]
