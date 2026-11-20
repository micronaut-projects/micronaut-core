import { EachProperty, Parameter, Requires } from "java:io.micronaut.context.annotation";

/**
 * The configuration of one pool, under {@code pools.<name>}.
 */
@Requires({ property: "spec.name", value: "BeanWatchSnippetsTest" })
@EachProperty("pools")
export class PoolConfiguration {

    url: string | null = null;
    username: string | null = null;
    password: string | null = null;

    constructor(@Parameter readonly name: string) {
    }
}
