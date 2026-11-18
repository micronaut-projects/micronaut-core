// tag::imports[]
import { Around } from "java:io.micronaut.aop";
import { Retention, RetentionPolicy } from "java:java.lang.annotation";
import { annotation } from "micronaut";
// end::imports[]

// tag::annotation[]
export const Audited = annotation(
    Retention(RetentionPolicy.RUNTIME),
    Around({ proxyTarget: true, lazyInterceptorsPerTarget: true })
);
// end::annotation[]
