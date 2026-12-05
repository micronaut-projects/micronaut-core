import { Around } from "java:io.micronaut.aop";
import { annotation } from "micronaut";

export const Labelled = annotation(
    Around({ proxyTarget: true, lazyInterceptorsPerTarget: true })
);
