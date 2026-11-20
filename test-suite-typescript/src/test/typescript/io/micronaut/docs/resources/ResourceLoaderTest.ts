import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { MyResourceLoader } from "./MyResourceLoader";

@Property({ name: "spec.name", value: "ResourceLoaderTest" })
@MicronautTest({ startApplication: false, environments: ["test"] })
export class ResourceLoaderTest {

    @Inject
    private myResourceLoader!: MyResourceLoader;

    @Test
    testExampleForResourceResolver(): void {
        Assertions.assertNotNull(this.myResourceLoader);
        const text = this.myResourceLoader.getClasspathResourceAsText("hello.txt");
        Assertions.assertTrue(text.isPresent());
        Assertions.assertEquals("Hello!", text.get().trim());
    }
}
