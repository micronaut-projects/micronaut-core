import { HttpResponse } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { ShoppingCart } from "./ShoppingCart";

@Controller("/customBinding")
export class ShoppingCartController {

    // tag::method[]
    @Get("/typed")
    loadCart(shoppingCart: ShoppingCart): HttpResponse<Record<string, any>> { //<1>
        const responseMap: Record<string, any> = {};
        responseMap["sessionId"] = shoppingCart.sessionId;
        responseMap["total"] = shoppingCart.total;

        return HttpResponse.ok(responseMap);
    }
    // end::method[]
}
