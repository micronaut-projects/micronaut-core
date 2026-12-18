//tag::clazz[]
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Documented, ElementType, Retention, RetentionPolicy, Target } from "java:java.lang.annotation";
import { annotation } from "micronaut";

@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target([ElementType.PARAMETER])
@Bindable
class MetadataMembers {
}
export const Metadata = annotation(MetadataMembers);
//end::clazz[]
