// tag::class[]
import { AliasFor } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { ElementType, Retention, RetentionPolicy, Target } from "java:java.lang.annotation";
import { annotation } from "micronaut";

@Target([ElementType.FIELD, ElementType.PARAMETER, ElementType.ANNOTATION_TYPE])
@Retention(RetentionPolicy.RUNTIME)
@Bindable //<1>
class ShoppingCartMembers {
    @AliasFor({ annotation: Bindable, member: "value" })
    value?: string = "";
}
export const ShoppingCart = annotation(ShoppingCartMembers);
// end::class[]
