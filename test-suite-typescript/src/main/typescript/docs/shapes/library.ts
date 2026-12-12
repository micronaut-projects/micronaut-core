import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

// tag::inline[]
@Singleton
export class Library {
    summary(): { total: int; newest: { title: string } | null } { // <1>
        return { total: 2, newest: { title: "Go" } };
    }

    search(filter: { text: string; limit?: int }): string[] { // <2>
        return [];
    }
}
// end::inline[]
