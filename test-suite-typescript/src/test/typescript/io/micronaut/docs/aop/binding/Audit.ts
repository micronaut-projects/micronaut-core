// tag::imports[]
import { Around, InterceptorBinding } from "java:io.micronaut.aop";
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Documented, ElementType, Repeatable, Retention, RetentionPolicy, Target } from "java:java.lang.annotation";
import { annotation } from "micronaut";
import { Audits } from "./Audits";
// end::imports[]

// tag::annotation[]
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target([ElementType.TYPE, ElementType.METHOD])
@Repeatable(Audits) // <1>
@Around
@InterceptorBinding({ bindMembers: true, matchAllOccurrences: true }) // <2>
class AuditMembers {
    declare value: string; // <3>

    @NonBinding // <4>
    reason?: string = "";
}
export const Audit = annotation(AuditMembers);
// end::annotation[]
