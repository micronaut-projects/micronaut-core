import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Repeatable } from "java:java.lang.annotation";
import { annotation } from "micronaut";

// tag::repeatable[]
class AuditsMembers {
    declare value: (typeof Audit)[];
}
export const Audits = annotation(AuditsMembers);

@Repeatable(Audits)
class AuditMembers {
    declare value: string;
}
export const Audit = annotation(AuditMembers);
// end::repeatable[]

@Requires({ property: "spec.name", value: "DecoratorsTest" })
@Singleton
@Audit("created")
@Audit("paid")
export class Orders {
}
