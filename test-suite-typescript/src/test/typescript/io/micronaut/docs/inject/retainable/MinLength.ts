//tag::imports[]
import { AliasFor } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";
import type { int } from "micronaut";
import { Limit } from "./Limit";
//end::imports[]

//tag::class[]
@Limit({ min: 5 }) // <1>
class MinLengthMembers {
    @AliasFor({ annotation: Limit, member: "min", applyDefault: true }) // <2>
    value?: int = 5;
}
export const MinLength = annotation(MinLengthMembers);
//end::class[]
