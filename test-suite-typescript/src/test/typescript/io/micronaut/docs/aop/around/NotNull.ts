// tag::imports[]
import { Around } from "java:io.micronaut.aop";
import { Documented, ElementType, Retention, RetentionPolicy, Target } from "java:java.lang.annotation";
import { annotation } from "micronaut";
// end::imports[]

// tag::annotation[]
export const NotNull = annotation(
    Documented,
    Retention(RetentionPolicy.RUNTIME), // <1>
    Target([ElementType.TYPE, ElementType.METHOD]), // <2>
    Around // <3>
);
// end::annotation[]
