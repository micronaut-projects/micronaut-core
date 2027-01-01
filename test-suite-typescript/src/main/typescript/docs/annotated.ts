import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotated } from "micronaut";
import type { int } from "micronaut";

// tag::annotated[]
export interface Member {
    displayName: string;
    since: int;
}

annotated<Member>({ displayName: JsonProperty("display_name") }); // <1>
// end::annotated[]

@Singleton
export class Members {
    find(name: string): Member {
        return { displayName: name, since: 2020 };
    }
}
