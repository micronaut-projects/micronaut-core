import { ApplicationContext } from "java:io.micronaut.context";
import { Environment, PropertySource, PropertySourceImporter } from "java:io.micronaut.context.env";
import { ResourceLoader } from "java:io.micronaut.core.io";
import { ConnectionString } from "java:io.micronaut.core.util";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Optional } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { JavaOptional } from "micronaut";
import { DemoImport, DemoPropertySourceImporter } from "./DemoPropertySourceImporter";

// The context an importer is given, as the Java test writes it with an anonymous class: only the import declaration
// and the environment are asked for
export interface DemoImportContext extends PropertySourceImporter.ImportContext<DemoImport> {}
export class DemoImportContext implements PropertySourceImporter.ImportContext.Required<DemoImport> {
    constructor(private readonly context: ApplicationContext, private readonly declaration: DemoImport) {
    }

    environment(): Environment {
        return this.context.getEnvironment();
    }

    connectionString(): ConnectionString {
        return ConnectionString.parse("demo://defaults");
    }

    importDeclaration(): DemoImport {
        return this.declaration;
    }

    parentOrigin(): PropertySource.Origin {
        return PropertySource.Origin.of("classpath:application.yml");
    }

    importPropertySource(resourceLoader: ResourceLoader, resourcePath: string, sourceName: string, origin: PropertySource.Origin | (() => string)): JavaOptional<PropertySource>;
    importPropertySource(content: string, sourceName: string, extension: string, origin: PropertySource.Origin | (() => string)): JavaOptional<PropertySource>;
    importPropertySource(): JavaOptional<PropertySource> {
        return Optional.empty();
    }

    importClasspathPropertySource(): JavaOptional<PropertySource> {
        return Optional.empty();
    }
}

@MicronautTest
export class DemoPropertySourceImporterTest {

    // tag::test[]
    @Test
    importsDemoDefaults(): void {
        const context = ApplicationContext.run();
        try {
            const importer = new DemoPropertySourceImporter();
            const declaration = importer.newImportDeclaration(ConnectionString.parse("demo://defaults"));
            const importContext = new DemoImportContext(context, declaration);

            const propertySource = importer.importPropertySource(importContext);

            Assertions.assertTrue(propertySource.isPresent());
            Assertions.assertEquals("hello-from-demo-importer", propertySource.get().get("demo.message"));
        } finally {
            context.close();
        }
    }
    // end::test[]
}
