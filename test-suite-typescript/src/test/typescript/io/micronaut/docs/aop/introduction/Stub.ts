// tag::imports[]
import { Introduction } from "java:io.micronaut.aop";
import { Bean } from "java:io.micronaut.context.annotation";
import { Documented, ElementType, Retention, RetentionPolicy, Target } from "java:java.lang.annotation";
import { annotation } from "micronaut";
// end::imports[]

// tag::class[]
@Introduction // <1>
@Bean // <2>
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target([ElementType.TYPE, ElementType.ANNOTATION_TYPE, ElementType.METHOD])
class StubMembers {
    value?: string = "";
}
export const Stub = annotation(StubMembers);
// end::class[]
