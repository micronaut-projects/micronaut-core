import { Introspected } from "java:io.micronaut.core.annotation";

// tag::beans[]
@Introspected
export class ChristmasPresent {
    constructor(
        readonly packagingColor: string | null,
        readonly type: string,
        readonly weight: number,
        readonly greetingCard: string | null) {
    }
}

@Introspected
export class PresentPackaging {
    constructor(
        readonly weight: number,
        readonly color: string) {
    }
}

@Introspected
export class Present {
    constructor(
        readonly weight: number,
        readonly type: string) {
    }
}
// end::beans[]
