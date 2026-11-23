// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { PathVariables } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Integer } from "java:java.lang";
// end::imports[]

@Requires({ property: "spec.name", value: "ItemControllerTest" })
// tag::class[]
@Controller
export class ItemController {
// end::class[]

    // tag::item[]
    @Get("/items/{id}{/page}") // <1>
    item(pathVariables: PathVariables): string { // <2>
        const id = pathVariables.getLong("id"); // <3>
        const page = pathVariables.getInt("page", 1); // <4>
        return `Item ${id}, page ${page}`;
    }
    // end::item[]

    // tag::lists[]
    @Get("/tags/{tags}")
    tags(pathVariables: PathVariables): string {
        const tags = pathVariables.getStrings("tags"); // <1>
        return `Tags ${tags}`;
    }

    @Get("/sum/{numbers}")
    sum(pathVariables: PathVariables): string {
        const numbers = pathVariables.getList("numbers", Integer); // <2>
        let sum = 0;
        for (const number of numbers) {
            sum += number;
        }
        return `Sum ${sum}`;
    }
    // end::lists[]

// tag::endclass[]
}
// end::endclass[]
