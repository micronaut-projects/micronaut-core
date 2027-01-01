import { AliasFor } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Documented, ElementType, Retention, RetentionPolicy, Target } from "java:java.lang.annotation";
import { annotation } from "micronaut";

//tag::clazz[]
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD) // <1>
@Bindable
class NameAuthorizationMembers {
    @AliasFor({ member: "name" })
    value?: string = "";

    @AliasFor({ member: "value" })
    name?: string = "";
}
export const NameAuthorization = annotation(NameAuthorizationMembers);
//end::clazz[]
