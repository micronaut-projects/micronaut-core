// tag::class[]
import { PropertySource, PropertySourceImporter } from "java:io.micronaut.context.env";
import { ConvertibleValues } from "java:io.micronaut.core.convert.value";
import { ConnectionString } from "java:io.micronaut.core.util";
import { String as JavaString } from "java:java.lang";
import { Map as JavaMap, Optional } from "java:java.util";
import type { JavaOptional } from "micronaut";

export class DemoImport {
    constructor(readonly path: string) {
    }
}

export class DemoPropertySourceImporter implements PropertySourceImporter.Required<DemoImport> {

    getProvider(): string {
        return "demo";
    }

    newImportDeclaration(connectionString: ConnectionString): DemoImport;
    newImportDeclaration(values: ConvertibleValues<any>): DemoImport;
    newImportDeclaration(given: ConnectionString | ConvertibleValues<any>): DemoImport {
        if (given instanceof ConnectionString) {
            return new DemoImport(given.getPath());
        }
        return new DemoImport(given.get("path", JavaString).orElse("defaults") ?? "defaults");
    }

    importPropertySource(context: PropertySourceImporter.ImportContext<DemoImport>): JavaOptional<PropertySource> {
        if ("defaults" !== context.importDeclaration().path) {
            return Optional.empty();
        }
        return Optional.of(PropertySource.of(
            "demo:defaults",
            JavaMap.of("demo.message", "hello-from-demo-importer")
        ));
    }
}
// end::class[]
