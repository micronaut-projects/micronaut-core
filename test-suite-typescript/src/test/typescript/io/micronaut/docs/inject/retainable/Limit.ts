//tag::imports[]
import { Retainable } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";
import type { int } from "micronaut";
//end::imports[]

//tag::class[]
@Retainable // <1>
class LimitMembers {
    min?: int = 0;
    max?: int = 100;
}
export const Limit = annotation(LimitMembers);
//end::class[]
