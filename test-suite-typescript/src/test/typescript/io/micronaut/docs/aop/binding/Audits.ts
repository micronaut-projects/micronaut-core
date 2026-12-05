import { Documented, ElementType, Retention, RetentionPolicy, Target } from "java:java.lang.annotation";
import { annotation } from "micronaut";
import type { Audit } from "./Audit";

@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target([ElementType.TYPE, ElementType.METHOD])
class AuditsMembers {
    declare value: (typeof Audit)[];
}
export const Audits = annotation(AuditsMembers);
