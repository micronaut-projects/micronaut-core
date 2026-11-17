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
    private productMappers!: ProductMappers;

    @Inject
    private productMappers2!: ProductMappers2;

    @Inject
    private christmasMappers!: ChristmasMappers;

    @Inject
    private additionalMappers!: AdditionalMappers;

    @Test
    testMappers(): void {
        // tag::mappers[]
        const productMappers = this.productMappers;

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
        const productMappers = this.productMappers2;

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
        const mappers = this.christmasMappers;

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
        const mappers = this.additionalMappers;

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
