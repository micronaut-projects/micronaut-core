import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { CustomZipCodeValidator } from "./CustomZipCodeValidator";
import { ZipCodeValidator } from "./ZipCodeValidator";

@MicronautTest
export class ComposedZipSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testTheAliasedMemberDefaultOverridesTheDeclaredStereotypeValue(): void {
        const definition = this.context.getBeanDefinition(ZipCodeValidator);
        Assertions.assertEquals(5, definition.intValue("io.micronaut.docs.inject.aliasfor.Size", "min").orElse(-1));
        Assertions.assertEquals(10, definition.intValue("io.micronaut.docs.inject.aliasfor.Size", "max").orElse(-1));
    }

    @Test
    testAnExplicitlySetMemberOverridesTheDeclaredStereotypeValue(): void {
        const definition = this.context.getBeanDefinition(CustomZipCodeValidator);
        Assertions.assertEquals(5, definition.intValue("io.micronaut.docs.inject.aliasfor.Size", "min").orElse(-1));
        Assertions.assertEquals(20, definition.intValue("io.micronaut.docs.inject.aliasfor.Size", "max").orElse(-1));
    }
}
