// tag::imports[]
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";
// end::imports[]

// tag::class[]
@Qualifier // <1>
export class CylindersMembers {
    declare value: int;

    @NonBinding // <2>
    description?: string;
}

export const Cylinders = annotation(CylindersMembers);
// end::class[]
