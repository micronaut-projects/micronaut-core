//tag::imports[]
import { AliasFor } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";
import type { int } from "micronaut";
import { Size } from "./Size";
//end::imports[]

//tag::class[]
@Size({ min: 5, max: 5 }) // <1>
class ComposedZipMembers {
    @AliasFor({ annotation: Size, member: "max", applyDefault: true }) // <2>
    max?: int = 10;
}
export const ComposedZip = annotation(ComposedZipMembers);
//end::class[]
