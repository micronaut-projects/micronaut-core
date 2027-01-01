// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import { Car } from "./Car";
// end::imports[]

// tag::class[]
export const Driver = annotation(
    Requires({ classes: Car }), // <1>
    Singleton // <2>
);
// end::class[]
