// tag::imports[]
import { HttpStatus } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Valid } from "java:jakarta.validation";
import { PaginationCommand } from "./PaginationCommand";
// end::imports[]

// tag::class[]
@Controller("/api")
export class BookmarkController {
    @Get("/bookmarks/list{?paginationCommand*}")
    list(@Valid paginationCommand: PaginationCommand | null): HttpStatus {
        return HttpStatus.OK;
    }
}
// end::class[]
