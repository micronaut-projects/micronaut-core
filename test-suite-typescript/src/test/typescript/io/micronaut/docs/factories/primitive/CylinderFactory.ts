// tag::imports[]
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Named } from "java:jakarta.inject";
import type { int } from "micronaut";
// end::imports[]

// tag::class[]
@Factory
export class CylinderFactory {
    @Bean
    @Named("V8") // <1>
    v8(): int {
        return 8;
    }

    @Bean
    @Named("V6") // <1>
    v6(): int {
        return 6;
    }
}
// end::class[]
