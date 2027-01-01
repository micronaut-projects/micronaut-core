import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Book } from "../requires/Book";
import { TextBook } from "./TextBook";
import { SomeInterfaceClientReplaceQualifiers } from "./qualifiers/annotations/beans/SomeInterfaceClientReplaceQualifiers";
import { SomeInterfaceReplaceQualifiersImplOneReplacement } from "./qualifiers/annotations/beans/SomeInterfaceReplaceQualifiersImplOneReplacement";
import { SomeInterfaceReplaceQualifiersImplTwoReplacement } from "./qualifiers/annotations/beans/SomeInterfaceReplaceQualifiersImplTwoReplacement";
import { SomeInterfaceClientReplaceNamed } from "./qualifiers/named/beans/SomeInterfaceClientReplaceNamed";
import { SomeInterfaceReplaceNamedImplOneReplacement } from "./qualifiers/named/beans/SomeInterfaceReplaceNamedImplOneReplacement";
import { SomeInterfaceReplaceNamedImplTwoReplacement } from "./qualifiers/named/beans/SomeInterfaceReplaceNamedImplTwoReplacement";

@MicronautTest
export class ReplacesTest {

    @Inject
    private applicationContext!: ApplicationContext;

    @Inject
    private someInterfaceClientReplaceQualifiers!: SomeInterfaceClientReplaceQualifiers;

    @Inject
    private someInterfaceClientReplaceNamed!: SomeInterfaceClientReplaceNamed;

    @Test
    testReplaces(): void {
        Assertions.assertEquals("An OK Novel", this.applicationContext.getBean(Book).getTitle());
        Assertions.assertEquals("Learning 305", this.applicationContext.getBean(TextBook).getTitle());

        Assertions.assertTrue(this.someInterfaceClientReplaceQualifiers.getSomeInterfaceOne() instanceof SomeInterfaceReplaceQualifiersImplOneReplacement);
        Assertions.assertTrue(this.someInterfaceClientReplaceQualifiers.getSomeInterfaceTwo() instanceof SomeInterfaceReplaceQualifiersImplTwoReplacement);

        Assertions.assertTrue(this.someInterfaceClientReplaceNamed.getSomeInterfaceOne() instanceof SomeInterfaceReplaceNamedImplOneReplacement);
        Assertions.assertTrue(this.someInterfaceClientReplaceNamed.getSomeInterfaceTwo() instanceof SomeInterfaceReplaceNamedImplTwoReplacement);
    }
}
