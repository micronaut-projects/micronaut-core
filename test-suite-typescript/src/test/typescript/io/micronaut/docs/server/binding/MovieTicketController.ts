// tag::imports[]
import { HttpStatus } from "java:io.micronaut.http";
import { Controller, Get, RequestBean } from "java:io.micronaut.http.annotation";
import { Valid } from "java:jakarta.validation";
import { MovieTicketBean } from "./MovieTicketBean";
// end::imports[]

// tag::class[]
@Controller("/api")
export class MovieTicketController {
    // You can also omit query parameters like:
    // @Get("/movie/ticket/{movieId}
    @Get("/movie/ticket/{movieId}{?minPrice,maxPrice}")
    list(@Valid @RequestBean bean: MovieTicketBean): HttpStatus {
        return HttpStatus.OK;
    }
}
// end::class[]
