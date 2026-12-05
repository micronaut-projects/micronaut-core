import { ApplicationContext } from "java:io.micronaut.context";
import { ConfigurationProperties, Context, Requires } from "java:io.micronaut.context.annotation";
import { BeanInstantiationException } from "java:io.micronaut.context.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Pattern } from "java:jakarta.validation.constraints";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Requires({ property: "spec.name", value: "ConfigurationValidationSpec" })
@Context
@ConfigurationProperties("framework")
export class FrameworkConfiguration {
    @Pattern({ regexp: "groovy|java|kotlin|typescript" })
    language: string | null = null;
}

@MicronautTest({ startApplication: false })
export class ConfigurationValidationSpec {
    @Test
    configurationIsValidatedAsTheContextStarts(): void {
        const failure = Assertions.assertThrows(BeanInstantiationException, () => {
            ApplicationContext.run({ "spec.name": "ConfigurationValidationSpec", "framework.language": "scala" }, "test");
        });

        Assertions.assertTrue(failure.getMessage()!.includes('language - must match "groovy|java|kotlin|typescript"'), failure.getMessage()!);
    }
}
