import { ConvertibleValues } from "java:io.micronaut.core.convert.value";
import { ConnectionString } from "java:io.micronaut.core.util";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Long } from "java:java.lang";
import { Map as JavaMap } from "java:java.util";
import { TimeUnit } from "java:java.util.concurrent";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { DemoImport, DemoImporter, Ready, Upper } from "./implementing/interfaces";
import { javaClass, javaType } from "./reflect";

// What a class has from the Java interface it implements: Java calls the methods it writes, also one method that
// stands for several of one name.
@MicronautTest
export class JavaInterfacesTest {
    @Inject
    private upper!: Upper;

    @Test
    implementsTheJavaInterfaceWithItsDefaultMethods(): void {
        Assertions.assertEquals("SAM", this.upper.apply("Sam"));
        const type = javaType("docs.implementing.Upper");
        Assertions.assertTrue(javaType("java.util.function.Function").isAssignableFrom(javaClass("docs.implementing.Upper")));
        Assertions.assertEquals("SAM", type.getMethod("apply", javaClass("java.lang.Object")).invoke(this.upper, "Sam"));
        Assertions.assertNotNull(type.getMethod("andThen", javaClass("java.util.function.Function")));
    }

    @Test
    javaReachesOneMethodThroughEachOverload(): void {
        const importer = new DemoImporter();
        const type = javaType("io.micronaut.context.env.PropertySourceImporter");

        const parsed = type.getMethod("newImportDeclaration", javaClass("io.micronaut.core.util.ConnectionString"))
            .invoke(importer, ConnectionString.parse("demo://some/path")) as DemoImport;
        Assertions.assertEquals("some/path", parsed.path);

        const fromValues = type.getMethod("newImportDeclaration", javaClass("io.micronaut.core.convert.value.ConvertibleValues"))
            .invoke(importer, ConvertibleValues.of(JavaMap.of("path", "ignored"))) as DemoImport;
        Assertions.assertEquals("defaults", fromValues.path);
    }

    @Test
    javaReachesAMethodWithAnOptionalParameterThroughEachOverload(): void {
        const ready = new Ready();
        const type = javaType("java.util.concurrent.Future");

        Assertions.assertEquals("now", type.getMethod("get").invoke(ready));
        Assertions.assertEquals("within 2000 ms",
            type.getMethod("get", Long.TYPE, javaClass("java.util.concurrent.TimeUnit")).invoke(ready, 2, TimeUnit.SECONDS));
        Assertions.assertEquals("now", ready.get());
        Assertions.assertEquals("within 2000 ms", ready.get(2, TimeUnit.SECONDS));
    }
}
