// tag::imports[]
import { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { ServerRequestContext } from "java:io.micronaut.http.context";
// end::imports[]

// tag::class[]
@Controller("/request")
export class MessageController {
// end::class[]

    // tag::request[]
    @Get("/hello") // <1>
    hello(request: HttpRequest<any>): HttpResponse<string> {
        const name = request.getParameters()
            .getFirst("name")
            .orElse("Nobody"); // <2>

        return HttpResponse.ok(`Hello ${name}!!`)
            .header("X-My-Header", "Foo"); // <3>
    }
    // end::request[]

    // tag::static-request[]
    @Get("/hello-static") // <1>
    helloStatic(): HttpResponse<string> {
        const request = ServerRequestContext.currentRequest() // <1>
            .orElse(null);
        if (request === null) {
            throw new Error("No request present");
        }
        const name = request.getParameters()
            .getFirst("name")
            .orElse("Nobody");

        return HttpResponse.ok(`Hello ${name}!!`)
            .header("X-My-Header", "Foo");
    }
    // end::static-request[]

    // tag::request-context[]
    @Get("/hello-reactor")
    async helloReactor(): Promise<HttpResponse<string>> { // <1>
        const request = ServerRequestContext.currentRequest() // <2>
            .orElse(null);
        if (request === null) {
            throw new Error("No request present");
        }
        const name = request.getParameters()
            .getFirst("name")
            .orElse("Nobody");

        return HttpResponse.ok(`Hello ${name}!!`)
            .header("X-My-Header", "Foo");
    }
    // end::request-context[]

// tag::endclass[]
}
// end::endclass[]
