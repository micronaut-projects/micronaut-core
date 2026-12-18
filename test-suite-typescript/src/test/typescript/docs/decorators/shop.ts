// tag::controller[]
import { Controller, Get, QueryValue } from "java:io.micronaut.http.annotation";
import { Property, Requires } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

// end::controller[]
@Requires({ property: "spec.name", value: "DecoratorsTest" })
// tag::controller[]
@Controller("/shop") // <1>
@Requires({ property: "shop.enabled", value: "true" }) // <2>
export class ShopController {
    constructor(@Property({ name: "shop.limit" }) private readonly limit: int) { // <3>
    }

    @Get("/items")
    items(@QueryValue("page") page: int | null): string[] { // <4>
        return [];
    }
}
// end::controller[]
