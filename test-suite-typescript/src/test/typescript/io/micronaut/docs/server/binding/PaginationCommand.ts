import { Introspected } from "java:io.micronaut.core.annotation";
import { Pattern, Positive, PositiveOrZero } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@Introspected
export class PaginationCommand {
    @PositiveOrZero
    offset: int | null = null;

    @Positive
    max: int | null = null;

    @Pattern({ regexp: "name|href|title" })
    sort: string | null = null;

    @Pattern({ regexp: "asc|desc|ASC|DESC" })
    order: string | null = null;
}
