// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpMethod, HttpResponse, MediaType } from "java:io.micronaut.http";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { Set as JavaSet } from "java:java.util";
import { Item } from "./Item";
import { ItemRepository } from "./ItemRepository";
// end::imports[]

@Requires({ property: "spec.name", value: "ItemRoutesTest" })
// tag::clazz[]
@Singleton
export class ItemRoutes implements HttpRoutes.Required {

    constructor(private readonly items: ItemRepository) { // <1>
    }

    routes(routes: HttpRouteBuilder): void {
        routes.GET("/items/{id}", (request, pathVariables) => // <2>
            HttpResponse.ok(this.items.find(pathVariables.getLong("id"))));
        routes.POST("/items") // <3>
            .body(Item) // <4>
            .handle((request, pathVariables, item) => HttpResponse.created(this.items.save(item)));
        routes.GET("/items/{id}/name")
            .produces(MediaType.TEXT_PLAIN_TYPE) // <5>
            .handle((request, pathVariables) => HttpResponse.ok(this.items.find(pathVariables.getLong("id")).name));
        routes.DELETE("/items/{id}")
            .executeOn(TaskExecutors.BLOCKING) // <6>
            .handle((request, pathVariables) => {
                this.items.delete(pathVariables.getLong("id"));
                return HttpResponse.noContent();
            });
        routes.route(JavaSet.of(HttpMethod.PUT, HttpMethod.PATCH), "/items/{id}/touch") // <7>
            .produces(MediaType.TEXT_PLAIN_TYPE)
            .handle((request, pathVariables) =>
                HttpResponse.ok("touched " + pathVariables.getLong("id") + " with " + request.getMethod()));
        routes.route("PROPFIND", "/items").handle((request, pathVariables) => // <8>
            HttpResponse.ok("items: " + request.getMethodName()).contentType(MediaType.TEXT_PLAIN_TYPE));
        routes.GET("/items/count").handleAsync(async (request, pathVariables) => // <9>
            HttpResponse.ok(await this.items.countAsync()));
        routes.POST("/items/async")
            .body(Item)
            .handleAsync(async (request, pathVariables, item) => HttpResponse.created(await this.items.saveAsync(item))); // <10>
        routes.POST("/items/optional")
            .body(HttpRouteBuilder.nullableBody(Item)) // <11>
            .handle((request, pathVariables, item) => item == null ? HttpResponse.noContent() : HttpResponse.created(this.items.save(item)));
    }
}
// end::clazz[]
