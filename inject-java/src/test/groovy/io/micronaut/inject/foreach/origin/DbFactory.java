package io.micronaut.inject.foreach.origin;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

@Factory
@Requires(property = "spec.name", value = "EachBeanOriginSpec")
public class DbFactory {

    private record FactoryDb(String name) implements Db {
    }

    @Singleton
    @Primary
    @Named("reports")
    @Requires(property = "factory.kind", value = "primary-named")
    Db primaryNamed() {
        return new FactoryDb("factory");
    }

    @Singleton
    @Primary
    @Requires(property = "factory.kind", pattern = "primary|two-primaries")
    Db primary() {
        return new FactoryDb("factory");
    }

    @Singleton
    @Primary
    @Requires(property = "factory.kind", value = "two-primaries")
    Db secondPrimary() {
        return new FactoryDb("second");
    }

    @Singleton
    @Named("reports")
    @Requires(property = "factory.kind", value = "named")
    Db named() {
        return new FactoryDb("factory");
    }

    @Singleton
    @Requires(property = "factory.kind", value = "unqualified")
    Db unqualified() {
        return new FactoryDb("factory");
    }
}
