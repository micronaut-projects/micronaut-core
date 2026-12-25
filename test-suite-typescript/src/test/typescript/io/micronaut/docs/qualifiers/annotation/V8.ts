// tag::imports[]
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";
// end::imports[]

// tag::class[]
export const V8 = annotation(Qualifier);
// end::class[]
