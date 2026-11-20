import { Requires } from "java:io.micronaut.context.annotation";
import { IOUtils, ResourceResolver } from "java:io.micronaut.core.io";
import { Singleton } from "java:jakarta.inject";
import { BufferedReader, InputStreamReader } from "java:java.io";
import { Optional } from "java:java.util";
import type { JavaOptional } from "micronaut";

@Requires({ property: "spec.name", value: "ResourceLoaderTest" })
// tag::class[]
@Singleton
export class MyResourceLoader {

    constructor(private readonly resourceResolver: ResourceResolver) {  // <1>
    }

    getClasspathResourceAsText(path: string): JavaOptional<string> {
        const url = this.resourceResolver.getResource("classpath:" + path); // <2>
        if (url.isPresent()) {
            return Optional.of(IOUtils.readText(new BufferedReader(new InputStreamReader(url.get().openStream())))); // <3>
        } else {
            return Optional.empty();
        }
    }
}
// end::class[]
