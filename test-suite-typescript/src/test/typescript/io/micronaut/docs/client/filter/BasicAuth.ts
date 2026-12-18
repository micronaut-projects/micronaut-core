//tag::class[]
import { FilterMatcher } from "java:io.micronaut.http.annotation";
import { annotation } from "micronaut";

export const BasicAuth = annotation(FilterMatcher); // <1>
//end::class[]
