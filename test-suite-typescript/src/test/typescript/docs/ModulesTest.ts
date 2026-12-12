import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { List as JavaList } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
// tag::import[]
import { Book } from "./books";
// end::import[]
import { BookWithdrawn, Reviews, SignedBook } from "./modules";
import { javaClass, javaType } from "./reflect";

// Types of the tests that are made of types of the application, which the tests import by their path.
@MicronautTest
export class ModulesTest {
    @Inject
    private reviews!: Reviews;

    @Test
    theTestsUseTheTypesOfTheApplicationAsTheirOwn(): void {
        const signed = new SignedBook("Emma", 474, "Jane");
        const longest = this.reviews.longest([new Book("Dune", 412), signed]);
        Assertions.assertTrue(longest instanceof SignedBook);
        Assertions.assertEquals("Jane", (longest as SignedBook).signedBy);
        Assertions.assertEquals("Emma (474)", longest.label());

        const fromJava = javaType("docs.Reviews").getMethod("longest", javaClass("java.util.List"))
            .invoke(this.reviews, [JavaList.of(new Book("Dune", 412), signed)]);
        // Method.invoke returns an Object, which TypeScript is given as the Java bean it is
        Assertions.assertTrue(javaType("docs.SignedBook").isInstance(fromJava));
        Assertions.assertEquals("Jane", javaType("docs.SignedBook").getMethod("getSignedBy").invoke(fromJava));

        Assertions.assertEquals("docs.Book", javaType("docs.SignedBook").getSuperclass().getName());
        Assertions.assertThrows(javaClass("docs.BookNotFound"), () => {
            throw new BookWithdrawn("Dune");
        });
    }
}
