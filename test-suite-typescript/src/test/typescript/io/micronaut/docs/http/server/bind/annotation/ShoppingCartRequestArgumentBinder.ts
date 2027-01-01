// tag::class[]
import { ArgumentBinder } from "java:io.micronaut.core.bind";
import { ArgumentConversionContext, ConversionService } from "java:io.micronaut.core.convert";
import { HttpRequest } from "java:io.micronaut.http";
import { AnnotatedRequestArgumentBinder } from "java:io.micronaut.http.bind.binders";
import { Singleton } from "java:jakarta.inject";
import type { JavaClass } from "micronaut";
import { ShoppingCart } from "./ShoppingCart";

@Singleton
export class ShoppingCartRequestArgumentBinder
        implements AnnotatedRequestArgumentBinder.Required<typeof ShoppingCart, any> { //<1>

    constructor(private readonly conversionService: ConversionService) {
    }

    getAnnotationType(): JavaClass<typeof ShoppingCart> {
        return ShoppingCart;
    }

    bind(context: ArgumentConversionContext<any>,
         source: HttpRequest<any>): ArgumentBinder.BindingResult<any> { //<2>

        const parameterName = context.getAnnotationMetadata()
            .stringValue(ShoppingCart)
            .orElse(context.getArgument().getName())!;

        const cookie = source.getCookies().get("shoppingCart");
        if (cookie === null) {
            return ArgumentBinder.BindingResult.EMPTY;
        }

        const cookieValue = JSON.parse(cookie.getValue());

        const value = this.conversionService.convert(cookieValue[parameterName], context);
        return value.isPresent()
            ? ArgumentBinder.BindingResult.converted(value.get())
            : ArgumentBinder.BindingResult.EMPTY;
    }
}
// end::class[]
