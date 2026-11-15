import { Raising } from "java:example.notices";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { BookNotFound } from "./books";

// A Java method that throws the exception of an error class hands a catch block an error of the class.
@MicronautTest
export class CaughtTest {
    @Test
    catchesTheErrorAJavaMethodThrows(): void {
        const thrown = new BookNotFound("Dune");
        try {
            Raising.raise(thrown);
            Assertions.fail("nothing was thrown");
        } catch (e) {
            Assertions.assertTrue(e instanceof BookNotFound);
            Assertions.assertTrue(e === thrown);
            Assertions.assertEquals("Dune", (e as BookNotFound).title);
        }
    }
}
