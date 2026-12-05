import { Requires } from "java:io.micronaut.context.annotation";
import { HttpStatus, MediaType } from "java:io.micronaut.http";
import { Consumes, Controller, Post, Status } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";
import { Point } from "./Point";

@Requires({ property: "spec.name", value: "PointControllerTest" })
// tag::class[]
@Controller("/point")
export class PointController {
    @Post({ uri: "/no-body-json" })
    @Status(HttpStatus.CREATED)
    noBodyJson(x: int, y: int): Point { // <1>
        return new Point(x, y);
    }

    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Post("/no-body-form")
    @Status(HttpStatus.CREATED)
    noBodyForm(x: int, y: int): Point { // <2>
        return new Point(x, y);
    }
}
// end::class[]
