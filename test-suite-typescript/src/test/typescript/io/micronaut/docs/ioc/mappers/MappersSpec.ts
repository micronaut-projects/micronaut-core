import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { IllegalArgumentException } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { AdditionalMappers, Card } from "./AdditionalMappers";
import { ChristmasMappers } from "./ChristmasMappers";
import { Present, PresentPackaging } from "./ChristmasTypes";
import { Product } from "./Product";
import { ProductMappers } from "./ProductMappers";
import { ProductMappers2 } from "./ProductMappers2";

@MicronautTest
export class MappersSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testMappers(): void {
        // tag::mappers[]
        const productMappers = this.context.getBean(ProductMappers);

        const productDTO = productMappers.toProductDTO(new Product(
            "MacBook",
            910.50,
            "Apple"
        ));

        Assertions.assertEquals("MacBook", productDTO.name);
        Assertions.assertEquals("$1821.00", productDTO.price);
        Assertions.assertEquals("Great Product Company", productDTO.distributor);
        // end::mappers[]
    }

    @Test
    testError(): void {
        const productMappers = this.context.getBean(ProductMappers2);

        Assertions.assertThrows(IllegalArgumentException, () =>
            productMappers.toProductDTO(new Product(
                "MacBook",
                910.50,
                "Apple"
            ))
        );
    }

    @Test
    testMerging(): void {
        // tag::merge[]
        const mappers = this.context.getBean(ChristmasMappers);

        const result = mappers.merge(
            new PresentPackaging(1, "red"),
            new Present(10, "teddy bear")
        );

        Assertions.assertEquals(11, result.weight);
        Assertions.assertEquals("red", result.packagingColor);
        Assertions.assertEquals("teddy bear", result.type);
        Assertions.assertEquals("Merry christmas", result.greetingCard);
        // end::merge[]
    }

    @Test
    testAdditionalMappers(): void {
        // tag::additional[]
        const mappers = this.context.getBean(AdditionalMappers);

        let result = mappers.merge(
            new PresentPackaging(1, "red"),
            new Present(10, "teddy bear"),
            new Card("Merry Christmas!")
        );

        Assertions.assertEquals(10, result.weight);
        Assertions.assertNull(result.packagingColor);
        Assertions.assertEquals("teddy bear", result.type);
        Assertions.assertEquals("Merry Christmas!", result.greetingCard);

        result = mappers.update(
            result,
            new Map<string, any>([
                ["packagingColor", "blue"],
                ["christmasCard", "Merry Christmas!"]
            ])
        );

        Assertions.assertEquals(10, result.weight);
        Assertions.assertEquals("blue", result.packagingColor);
        Assertions.assertEquals("teddy bear", result.type);
        Assertions.assertEquals("Merry Christmas!!!", result.greetingCard);

        result = mappers.mergeWithMergeStrategy(
            new PresentPackaging(1, "red"),
            new Present(10, "teddy bear")
        );

        Assertions.assertEquals(11, result.weight);
        Assertions.assertEquals("red", result.packagingColor);
        Assertions.assertEquals("teddy bear", result.type);
        // end::additional[]
    }
}
