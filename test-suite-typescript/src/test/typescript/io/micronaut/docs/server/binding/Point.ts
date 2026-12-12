import { Introspected, ReflectiveAccess } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@ReflectiveAccess
@Introspected
export class Point {
    constructor(public x: int, public y: int) {
    }
}
