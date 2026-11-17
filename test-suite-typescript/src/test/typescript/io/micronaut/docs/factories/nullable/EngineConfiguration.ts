import { EachProperty } from "java:io.micronaut.context.annotation";
import { Toggleable } from "java:io.micronaut.core.util";
import { NotNull } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

// tag::class[]
@EachProperty("engines")
export class EngineConfiguration implements Toggleable {

    enabled: boolean = true;

    @NotNull
    cylinders: int | null = null;

    isEnabled(): boolean {
        return this.enabled;
    }
}
// end::class[]
