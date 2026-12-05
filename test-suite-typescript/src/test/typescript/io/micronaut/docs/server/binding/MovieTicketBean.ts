// tag::imports[]
import { Introspected } from "java:io.micronaut.core.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { PathVariable, QueryValue } from "java:io.micronaut.http.annotation";
import { PositiveOrZero } from "java:jakarta.validation.constraints";
// end::imports[]

// tag::class[]
@Introspected
export class MovieTicketBean {
    constructor(
        readonly httpRequest: HttpRequest<any>,
        @PathVariable readonly movieId: string,
        @QueryValue @PositiveOrZero readonly minPrice: number | null,
        @QueryValue @PositiveOrZero readonly maxPrice: number | null) {
    }
}
// end::class[]
