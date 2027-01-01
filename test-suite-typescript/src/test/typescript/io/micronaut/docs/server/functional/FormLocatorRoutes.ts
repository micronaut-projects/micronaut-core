// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpResponse } from "java:io.micronaut.http";
import { HttpRouteBuilder, HttpRoutes, LocatedHttpRouteBuilder, LocatedRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
// end::imports[]

// tag::clazz[]
/**
 * A located target.
 */
export class Cart {
    constructor(readonly customer: string) {
    }
}

// end::clazz[]
@Requires({ property: "spec.name", value: "FormLocatorRoutesTest" })
// tag::clazz[]
@Singleton
export class FormLocatorRoutes implements HttpRoutes.Required {

    private readonly cartRoutes = new CartRoutes();

    routes(routes: HttpRouteBuilder): void {
        routes.locator("/carts") // <1>
            .form() // <2>
            .locate((request, pathVariables, form) =>
                new Cart(form.getString("customer", "guest")), this.cartRoutes); // <3>
    }
}

/**
 * The routes of a located cart.
 */
export class CartRoutes implements LocatedRoutes<Cart> {

    targetType(): Argument<Cart> {
        return Argument.of(Cart);
    }

    routes(cart: LocatedHttpRouteBuilder<Cart>): void {
        cart.POST("/items").form().handle((request, pathVariables, located, form) => // <4>
            HttpResponse.ok(located.customer + " added " + form.getString("item")));
        cart.GET("/").handle((request, pathVariables, located) => HttpResponse.ok(located.customer)); // <5>
    }
}
// end::clazz[]
