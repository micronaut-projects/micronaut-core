import { Documented, ElementType, Target } from "java:java.lang.annotation";
import { annotation } from "micronaut";
import type { int } from "micronaut";

// tag::class[]
@Documented
@Target(ElementType.PARAMETER)
class CylindersMembers {
    value: int = 8;
}
export const Cylinders = annotation(CylindersMembers);
// end::class[]
