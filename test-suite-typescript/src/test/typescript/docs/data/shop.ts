import { ConfigurationProperties, Requires } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

@Requires({ property: "spec.name", value: "DataTest" })
// tag::configuration[]
@ConfigurationProperties("shop")
export class ShopConfiguration {
    name: string = "unnamed";
    limit: int = 10;
    tags: string[] = [];
}
// end::configuration[]
