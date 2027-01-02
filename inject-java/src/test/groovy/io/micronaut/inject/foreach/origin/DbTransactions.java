package io.micronaut.inject.foreach.origin;

import io.micronaut.context.annotation.EachBean;
import io.micronaut.context.annotation.Parameter;

/**
 * Derived from the origin through another bean.
 */
@EachBean(DbOperations.class)
public class DbTransactions implements HasName {

    private final DbOperations operations;

    DbTransactions(@Parameter DbOperations operations) {
        this.operations = operations;
    }

    @Override
    public String name() {
        return operations.name();
    }
}
