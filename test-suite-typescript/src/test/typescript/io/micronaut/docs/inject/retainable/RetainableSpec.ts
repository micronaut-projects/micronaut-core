import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Map as JavaMap, Set as JavaSet } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { CodeValidator } from "./CodeValidator";
import { Limit } from "./Limit";
import { MaxLength } from "./MaxLength";
import { MinLength } from "./MinLength";

@MicronautTest
export class RetainableSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testEachComposedAnnotationReportsTheOccurrenceItIntroduced(): void {
        const definition = this.context.getBeanDefinition(CodeValidator);

        //tag::read[]
        const min = definition.getAnnotation(MinLength)!.getStereotypes()!.get(0);
        const max = definition.getAnnotation(MaxLength)!.getStereotypes()!.get(0);

        Assertions.assertEquals("io.micronaut.docs.inject.retainable.Limit", min.getAnnotationName());
        Assertions.assertEquals(JavaMap.of("min", 3), min.getValues()); // @Limit(min = 3)
        Assertions.assertEquals(JavaMap.of("max", 9), max.getValues()); // @Limit(max = 9)
        //end::read[]
    }

    @Test
    testTheFlatIndexCannotAttributeTheOccurrences(): void {
        const definition = this.context.getBeanDefinition(CodeValidator);

        Assertions.assertEquals(
            JavaSet.of("io.micronaut.docs.inject.retainable.MinLength", "io.micronaut.docs.inject.retainable.MaxLength"),
            JavaSet.copyOf(definition.getAnnotationNamesByStereotype(Limit))
        );
    }
}
