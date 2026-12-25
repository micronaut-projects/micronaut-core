import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { provided } from "micronaut";
import type { int } from "micronaut";

/** What the configuration is bound to: an abstract class whose methods Micronaut implements, which is an interface to Java. */
@ConfigurationProperties("books")
export abstract class BookLimits {
    @Bindable({ defaultValue: "2" })
    getLimit(): int {
        return provided();
    }
}
