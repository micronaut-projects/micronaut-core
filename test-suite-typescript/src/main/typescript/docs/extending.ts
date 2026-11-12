import { Singleton } from "java:jakarta.inject";
import { Notice } from "java:example.notices";

// tag::extends[]
@Singleton
export class Closing extends Notice {
    body(): string { // <1>
        return "we close at five";
    }

    heading(): string {
        return `${super.heading()} for today`; // <2>
    }

    announce(): string {
        return `Attention. ${this.text()}`; // <3>
    }
}
// end::extends[]
