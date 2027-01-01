import { Argument, TypeHierarchies } from "java:io.micronaut.core.type";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Integer, Number as JavaNumber } from "java:java.lang";
import { AbstractList, ArrayList } from "java:java.util";
import { Callable } from "java:java.util.concurrent";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Payload } from "./Payload";

@MicronautTest
export class TypeHierarchyTest {

    @Test
    readsTheRecordedHierarchy(): void {
        // tag::usage[]
        const hierarchy = TypeHierarchies.find(Payload).orElseThrow(); // <1>

        const variables = hierarchy.getTypeVariables(); // <2>
        const superclass = hierarchy.getGenericSuperclass().orElseThrow(); // <3>
        const closure = hierarchy.getTypeClosure(Argument.of(Payload, Integer)); // <4>
        // end::usage[]

        Assertions.assertEquals("T", variables.get(0).getName());
        Assertions.assertEquals(JavaNumber, variables.get(0).getType());
        Assertions.assertEquals(ArrayList, superclass.getType());
        Assertions.assertTrue(superclass.getTypeParameters()[0].isTypeVariable());
        Assertions.assertEquals(hierarchy.getType(), closure.get(0).getType());
        Assertions.assertEquals(ArrayList, closure.get(1).getType());
        Assertions.assertEquals(AbstractList, closure.get(2).getType());
        Assertions.assertEquals(Integer, closure.get(1).getTypeParameters()[0].getType());
        Assertions.assertEquals(Callable, closure.get(closure.size() - 2).getType());
        Assertions.assertEquals("java.lang.Object", closure.get(closure.size() - 1).getType().getName());

        const arrayList = TypeHierarchies.find(ArrayList).orElseThrow();
        Assertions.assertEquals("E", arrayList.getTypeVariables().get(0).getName());
    }
}
