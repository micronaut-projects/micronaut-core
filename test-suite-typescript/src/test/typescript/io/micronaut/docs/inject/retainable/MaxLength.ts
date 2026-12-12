//tag::class[]
import { AliasFor } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";
import type { int } from "micronaut";
import { Limit } from "./Limit";

@Limit({ max: 50 })
class MaxLengthMembers {
    @AliasFor({ annotation: Limit, member: "max", applyDefault: true })
    value?: int = 50;
}
export const MaxLength = annotation(MaxLengthMembers);
//end::class[]
