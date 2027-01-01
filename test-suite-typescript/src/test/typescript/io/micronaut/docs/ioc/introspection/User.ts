// tag::imports[]
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
// end::imports[]

// tag::class[]
@Introspected
export class User {
    @JsonProperty("display_name")
    displayName: string | null = null;
}
// end::class[]
