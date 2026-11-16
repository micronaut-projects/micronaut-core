// tag::imports[]
import { Requires, Value } from "java:io.micronaut.context.annotation";
import { HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { Path } from "java:java.nio.file";
import { UUID } from "java:java.util";
import { Item } from "./Item";
import { ItemRepository } from "./ItemRepository";
// end::imports[]

@Requires({ property: "spec.name", value: "BodyRoutesTest" })
// tag::clazz[]
@Singleton
export class BodyRoutes implements HttpRoutes.Required {
    constructor(private readonly items: ItemRepository,
                @Value("${uploads.directory}") private readonly uploads: Path) {
    }

    routes(routes: HttpRouteBuilder): void {
        routes.POST("/async/items").body().handleAsync(async (request, pathVariables, body) => {
            const item = await body.body(Item); // <1>
            return HttpResponse.created(await this.items.saveAsync(item));
        });

        routes.POST("/async/items/import").body().handleAsync(async (request, pathVariables, body) => {
            const elements = body.elements(Item); // <2>
            for (let next = await elements.next(); next.isPresent(); next = await elements.next()) {
                await this.items.saveAsync(next.get());
            }
            return HttpResponse.accepted();
        });

        routes.POST("/async/notes")
            .consumes(MediaType.TEXT_PLAIN_TYPE)
            .body().handleAsync(async (request, pathVariables, body) => {
                const text = await body.text(1024); // <3>
                return HttpResponse.ok("received " + text.length + " characters");
            });

        routes.PUT("/async/files").consumes(MediaType.APPLICATION_OCTET_STREAM_TYPE).body().handleAsync(async (request, pathVariables, body) => {
            const destination = this.uploads.resolve(UUID.randomUUID() + ".bin");
            await body.transferTo(destination); // <4>
            return HttpResponse.created(destination.getFileName().toString());
        });

        routes.POST("/async/guarded").consumes(MediaType.APPLICATION_OCTET_STREAM_TYPE).body().handleAsync(async (request, pathVariables, body) => {
            if (!request.getHeaders().contains("X-Token")) {
                return HttpResponse.status(HttpStatus.UNAUTHORIZED); // <5>
            }
            const bytes = await body.bytes(64 * 1024);
            return HttpResponse.ok("accepted " + bytes.length + " bytes");
        });
    }
}
// end::clazz[]
