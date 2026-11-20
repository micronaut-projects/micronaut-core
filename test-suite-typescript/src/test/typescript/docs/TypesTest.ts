import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Integer } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { javaClass, javaType } from "./reflect";
import { CatalogueController, Counter, Runner, Shelf, Size, Wardrobe } from "./types/types";

// The Java types of a signature: inferred numbers, accessors, enums and unions of string literals.
@MicronautTest
export class TypesTest {
    @Inject
    private counter!: Counter;

    @Inject
    private shelf!: Shelf;

    @Inject
    private wardrobe!: Wardrobe;

    @Inject
    private runner!: Runner;

    @Inject
    private catalogue!: CatalogueController;

    @Test
    aNumberIsAnIntWhereItComesFromAnInt(): void {
        const type = javaType("docs.types.Counter");
        Assertions.assertEquals("int", type.getMethod("total").getReturnType().getName());
        Assertions.assertEquals("int", type.getMethod("most", Integer.TYPE).getReturnType().getName());
        Assertions.assertEquals("double", type.getMethod("half").getReturnType().getName());
        Assertions.assertEquals(2, this.counter.total());
        Assertions.assertEquals(2, this.counter.most());
        Assertions.assertEquals(1, this.counter.half());
    }

    @Test
    anAccessorIsAGetterAndASetter(): void {
        const type = javaType("docs.types.Shelf");
        Assertions.assertEquals("java.lang.String", type.getMethod("getName").getReturnType().getName());
        Assertions.assertNotNull(type.getMethod("setName", javaClass("java.lang.String")));
        Assertions.assertEquals("Shelf", this.shelf.name);
        this.shelf.name = "Top";
        Assertions.assertEquals("Top", this.shelf.name);
        this.shelf.name = "Shelf";
    }

    @Test
    anEnumIsAJavaEnum(): void {
        const size = javaType("docs.types.Size");
        Assertions.assertTrue(size.isEnum());
        const large = size.getField("LARGE").get(null);
        Assertions.assertEquals(true,
            javaType("docs.types.Wardrobe").getMethod("fits", javaClass("docs.types.Size")).invoke(this.wardrobe, large));
        Assertions.assertTrue(this.wardrobe.fits(Size.LARGE));
        Assertions.assertFalse(this.wardrobe.fits(Size.SMALL));
        Assertions.assertEquals(2, this.wardrobe.all().length);
    }

    @Test
    aUnionOfStringLiteralsWithANameIsAJavaEnum(): void {
        const mode = javaType("docs.types.Mode");
        Assertions.assertTrue(mode.isEnum());
        Assertions.assertEquals("VERY_SLOW", mode.getField("VERY_SLOW").getName());
        Assertions.assertEquals("slow", this.runner.next("fast"));
        Assertions.assertEquals("very-slow", this.runner.next("slow"));
    }

    @Test
    aDocumentedMethodRuns(): void {
        Assertions.assertEquals("Dune", this.catalogue.find(1)?.title);
        Assertions.assertNull(this.catalogue.find(2));
    }
}
