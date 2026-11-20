import { PropertySource, PropertySourceImporter } from "java:io.micronaut.context.env";
import { ConvertibleValues } from "java:io.micronaut.core.convert.value";
import { ConnectionString } from "java:io.micronaut.core.util";
import { Optional } from "java:java.util";
import { Future, TimeUnit } from "java:java.util.concurrent";
import type { JavaOptional } from "micronaut";
// tag::required[]
import { Function } from "java:java.util.function";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Upper implements Function.Required<string, string> { // <1>
    apply(value: string): string {
        return value.toUpperCase();
    }
}
// end::required[]

export class DemoImport {
    constructor(readonly path: string) {
    }
}

// A Java interface that declares two methods of one name: the class writes their signatures as overloads
export class DemoImporter implements PropertySourceImporter.Required<DemoImport> {
    getProvider(): string {
        return "demo";
    }

    // tag::overloads[]
    newImportDeclaration(connectionString: ConnectionString): DemoImport;
    newImportDeclaration(values: ConvertibleValues<any>): DemoImport;
    newImportDeclaration(given: ConnectionString | ConvertibleValues<any>): DemoImport {
        return given instanceof ConnectionString ? new DemoImport(given.getPath()) : new DemoImport("defaults");
    }
    // end::overloads[]

    importPropertySource(context: PropertySourceImporter.ImportContext<DemoImport>): JavaOptional<PropertySource> {
        return Optional.empty();
    }
}

// A Java interface that declares get() and get(long, TimeUnit): the class writes one method for both
export class Ready implements Future.Required<string> {
    cancel(mayInterruptIfRunning: boolean): boolean {
        return false;
    }

    isCancelled(): boolean {
        return false;
    }

    isDone(): boolean {
        return true;
    }

    // tag::optional[]
    get(timeout?: number, unit?: TimeUnit): string { // implements get() and get(long, TimeUnit)
        return timeout === undefined || unit === undefined ? "now" : `within ${unit.toMillis(timeout)} ms`;
    }
    // end::optional[]
}
