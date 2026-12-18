import { Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class ContextConsumer {

    @Value("#{ generateRandom(1, 10) }")
    randomField!: int;

}
