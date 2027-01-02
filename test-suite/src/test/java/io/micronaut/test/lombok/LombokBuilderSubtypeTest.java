package io.micronaut.test.lombok;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.beans.BeanIntrospection;
import lombok.Builder;
import lombok.Getter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class LombokBuilderSubtypeTest {

    @Test
    void theNamedBuildMethodMayReturnASubtype() {
        BeanIntrospection<Product> introspection = BeanIntrospection.getIntrospection(Product.class);

        Product product = introspection.builder().with("name", "Fred").build();

        assertInstanceOf(SpecialProduct.class, product);
        assertEquals("Fred", product.getName());
    }

    @Introspected
    @Getter
    @Builder(buildMethodName = "finish")
    static class Product {
        private final String name;

        static class ProductBuilder {
            SpecialProduct finish() {
                return new SpecialProduct(name);
            }
        }
    }

    static class SpecialProduct extends Product {
        SpecialProduct(String name) {
            super(name);
        }
    }
}
