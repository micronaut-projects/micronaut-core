import { Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { Produces } from "java:io.micronaut.http.annotation";
import { ExceptionHandler } from "java:io.micronaut.http.server.exceptions";
import { ErrorContext, ErrorResponseProcessor } from "java:io.micronaut.http.server.exceptions.response";
import { Singleton } from "java:jakarta.inject";
import { OutOfStockException } from "./OutOfStockException";

@Requires({ property: "spec.name", value: "ExceptionHandlerSpec" })
//tag::clazz[]
@Produces
@Singleton
@Requires({ classes: [OutOfStockException, ExceptionHandler] })
export class OutOfStockExceptionHandler implements ExceptionHandler<OutOfStockException, HttpResponse<unknown>> {
    constructor(private readonly errorResponseProcessor: ErrorResponseProcessor<unknown>) {
    }

    handle(request: HttpRequest<unknown>, e: OutOfStockException): HttpResponse<unknown> {
        return this.errorResponseProcessor.processResponse(ErrorContext.builder(request)
            .cause(e)
            .errorMessage("No stock available")
            .build(), HttpResponse.badRequest()); // <1>
    }
}
//end::clazz[]
