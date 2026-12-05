import { Requires } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { HttpResponse } from "java:io.micronaut.http";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { Valid } from "java:jakarta.validation";
import { NotBlank } from "java:jakarta.validation.constraints";

@Introspected
export class Product {
    constructor(@NotBlank readonly name: string) {
    }
}

@Requires({ property: "spec.name", value: "ValidatedRoutesTest" })
// tag::service[]
@Singleton
export class ProductService {
    save(@Valid product: Product): Product { // <1>
        return product;
    }
}
// end::service[]

@Requires({ property: "spec.name", value: "ValidatedRoutesTest" })
@Singleton
export class ValidatedRoutes implements HttpRoutes.Required {
    constructor(private readonly products: ProductService) {
    }

    routes(routes: HttpRouteBuilder): void {
        // tag::route[]
        routes.POST("/products").body(Product).handle((request, pathVariables, product) =>
            HttpResponse.created(this.products.save(product))); // <1>
        // end::route[]
    }
}
