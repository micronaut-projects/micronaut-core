import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { javaClass, javaType } from "./reflect";
import { Library } from "./shapes/library";

// An object type written in place in a signature is a shape, which the build names after where it is written.
@MicronautTest
export class ShapesTest {
    @Inject
    private library!: Library;

    @Test
    anObjectTypeWrittenInPlaceIsNamedAfterWhereItIs(): void {
        const summary = this.library.summary();
        Assertions.assertEquals(2, summary.total);
        Assertions.assertEquals("Go", summary.newest?.title);
        Assertions.assertEquals(0, this.library.search({ text: "Go" }).length);

        const type = javaType("docs.shapes.Library");
        Assertions.assertEquals("docs.shapes.LibrarySummaryResult", type.getMethod("summary").getReturnType().getName());
        Assertions.assertEquals("docs.shapes.LibrarySummaryResultNewest",
            javaType("docs.shapes.LibrarySummaryResult").getMethod("getNewest").getReturnType().getName());
        Assertions.assertNotNull(type.getMethod("search", javaClass("docs.shapes.LibrarySearchFilter")));
    }
}
