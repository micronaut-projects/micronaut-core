import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

@Serdeable
export class CustomError {
    status: int | null = null;
    error: string | null = null;
    message: string | null = null;
    path: string | null = null;
}
