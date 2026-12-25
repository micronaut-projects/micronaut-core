import type { long } from "micronaut";

export class Metadata {
    constructor(readonly version: number, readonly deploymentId: long) {
    }
}
