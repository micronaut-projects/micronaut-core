import { Around } from "java:io.micronaut.aop";
import { annotation } from "micronaut";

export const Timed = annotation(Around);
