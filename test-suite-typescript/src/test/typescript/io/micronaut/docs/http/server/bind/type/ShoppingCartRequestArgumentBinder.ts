// tag::class[]
import { ArgumentBinder } from "java:io.micronaut.core.bind";
import { ArgumentConversionContext } from "java:io.micronaut.core.convert";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest } from "java:io.micronaut.http";
import { TypedRequestArgumentBinder } from "java:io.micronaut.http.bind.binders";
import { Singleton } from "java:jakarta.inject";
import { ShoppingCart } from "./ShoppingCart";

@Singleton
export class ShoppingCartRequestArgumentBinder
        implements TypedRequestArgumentBinder.Required<ShoppingCart> {

    bind(context: ArgumentConversionContext<ShoppingCart>,
         source: HttpRequest<any>): ArgumentBinder.BindingResult<ShoppingCart> { //<1>

        const cookie = source.getCookies().get("shoppingCart");
        if (cookie === null) {
            return ArgumentBinder.BindingResult.empty();
        }

        const values = JSON.parse(cookie.getValue()); //<2>
        const shoppingCart = new ShoppingCart();
        shoppingCart.sessionId = String(values.sessionId);
        shoppingCart.total = values.total;
        return ArgumentBinder.BindingResult.converted(shoppingCart);
    }

    argumentType(): Argument<ShoppingCart> {
        return Argument.of(ShoppingCart); //<3>
    }
}
// end::class[]
