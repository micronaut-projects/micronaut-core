// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { IllegalArgumentException, IllegalStateException } from "java:java.lang";
import type { long } from "micronaut";
// end::imports[]

// tag::clazz[]
/**
 * Thrown when an order is not known.
 */
export class NoSuchOrder extends Error {
    constructor(id: long) {
        super("No order " + id);
    }
}

// end::clazz[]
@Requires({ property: "spec.name", value: "ErrorRoutesTest" })
// tag::clazz[]
@Singleton
export class ErrorRoutes implements HttpRoutes.Required {

    routes(routes: HttpRouteBuilder): void {
        routes.error(NoSuchOrder, (request, error) => // <1>
            HttpResponse.notFound({ error: error.message }));
        routes.status(HttpStatus.NOT_FOUND, request => // <2>
            HttpResponse.notFound({ error: "Nothing at " + request.getPath() }));

        routes.GET("/orders/{id}", (request, pathVariables) => {
            throw new NoSuchOrder(pathVariables.getLong("id"));
        });

        routes.path("/checkout", checkout => {
            checkout.error(IllegalArgumentException, (request, error) => // <3>
                HttpResponse.badRequest({ invalid: error.getMessage() }));
            checkout.errorAsync(IllegalStateException, async (request, error) => // <4>
                HttpResponse.status(HttpStatus.CONFLICT).body({ conflict: error.getMessage() }));
            checkout.POST("/{quantity}", (request, pathVariables) => {
                const quantity = pathVariables.getInt("quantity");
                if (quantity <= 0) {
                    throw new IllegalArgumentException("quantity must be positive");
                }
                if (quantity > 10) {
                    throw new IllegalStateException("not enough stock");
                }
                return HttpResponse.ok("ordered " + quantity).contentType(MediaType.TEXT_PLAIN_TYPE);
            });
        });

        routes.GET("/pricing/{quantity}", (request, pathVariables) => { // <5>
            if (pathVariables.getInt("quantity") <= 0) {
                throw new IllegalArgumentException("quantity must be positive");
            }
            return HttpResponse.ok("price").contentType(MediaType.TEXT_PLAIN_TYPE);
        });
    }
}
// end::clazz[]
