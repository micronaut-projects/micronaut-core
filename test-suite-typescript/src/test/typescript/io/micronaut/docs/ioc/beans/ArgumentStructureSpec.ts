import { BeanIntrospection } from "java:io.micronaut.core.beans";
import { Argument, GenericPlaceholder } from "java:io.micronaut.core.type";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { List } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Catalog } from "./Catalog";

@MicronautTest
export class ArgumentStructureSpec {

    @Test
    testArgumentStructure(): void {
        // tag::structure[]
        const introspection = BeanIntrospection.getIntrospection(Catalog);
        const prices = introspection.getRequiredProperty("prices", List).asArgument(); // number[]
        const items = introspection.getRequiredProperty("items", List).asArgument(); // T[]

        const price = prices.getTypeParameters()[0];
        Assertions.assertFalse(price.isWildcard()); // <1>
        Assertions.assertFalse(price.isUnresolvedTypeVariable());

        const variable = items.getTypeParameters()[0];
        Assertions.assertTrue(variable.isUnresolvedTypeVariable()); // <2>
        Assertions.assertEquals("T", (variable as GenericPlaceholder).getVariableName());

        const samples = variable.arrayType(); // <3>
        Assertions.assertTrue(samples.componentType()!.equalsStructure(variable));

        Assertions.assertTrue(variable.equalsType(Argument.OBJECT_ARGUMENT)); // <4>
        Assertions.assertFalse(variable.equalsStructure(Argument.OBJECT_ARGUMENT));
        // end::structure[]
    }
}
