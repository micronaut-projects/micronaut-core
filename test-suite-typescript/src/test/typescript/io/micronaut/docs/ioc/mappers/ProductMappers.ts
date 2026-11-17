import { provided } from "micronaut";
import { Product } from "./Product";
import { ProductDTO } from "./ProductDTO";

// tag::class[]
import { Mapper } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export abstract class ProductMappers {
    @Mapper.Mapping({
        to: "price",
        from: "#{product.price * 2}",
        format: "$#.00"
    })
    @Mapper.Mapping({
        to: "distributor",
        from: "#{this.getDistributor()}"
    })
    toProductDTO(product: Product): ProductDTO {
        return provided();
    }

    getDistributor(): string {
        return "Great Product Company";
    }
}
// end::class[]
