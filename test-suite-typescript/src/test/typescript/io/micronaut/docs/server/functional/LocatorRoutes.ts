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
export class Shop {
    constructor(readonly name: string, readonly items: string[]) {
    }
}

const SHOPS: Record<string, Shop> = {
    north: new Shop("north", ["tea", "coffee"]),
    south: new Shop("south", ["juice"])
};

// end::clazz[]
@Requires({ property: "spec.name", value: "LocatorRoutesTest" })
// tag::clazz[]
@Singleton
export class LocatorRoutes implements HttpRoutes.Required {
    private readonly shopRoutes = new ShopRoutes(); // <1>

    routes(routes: HttpRouteBuilder): void {
        routes.locate("/shops/{shop}", (request, pathVariables) => // <2>
            SHOPS[pathVariables.getString("shop")], this.shopRoutes);

        routes.locateAsync("/remote-shops/{shop}", async (request, pathVariables) => // <3>
            SHOPS[pathVariables.getString("shop")], this.shopRoutes);

        routes.locate("/archived-shops/{shop}", (request, pathVariables) => // <4>
            SHOPS[pathVariables.getString("shop")], shop => shop.items.length > 1 ? this.shopRoutes : SmallShopRoutes.INSTANCE);
    }
}

/**
 * The routes of a located shop.
 */
export class ShopRoutes implements LocatedRoutes<Shop> {
    targetType(): Argument<Shop> { // <5>
        return Argument.of(Shop);
    }

    routes(shop: LocatedHttpRouteBuilder<Shop>): void { // <6>
        shop.GET("/").handle((request, pathVariables, located) => HttpResponse.ok(located.name));
        shop.GET("/items/{index}").handle((request, pathVariables, located) =>
            HttpResponse.ok(located.items[pathVariables.getInt("index")]));
    }
}

/**
 * The routes of a shop with a single item.
 */
export class SmallShopRoutes implements LocatedRoutes<Shop> {
    static readonly INSTANCE = new SmallShopRoutes();

    targetType(): Argument<Shop> {
        return Argument.of(Shop);
    }

    routes(shop: LocatedHttpRouteBuilder<Shop>): void {
        shop.GET("/item", (request, pathVariables) =>
            HttpResponse.ok(LocatedRoutes.locatedTarget(pathVariables, Shop).items[0])); // <7>
    }
}
// end::clazz[]
