package io.micronaut.inject.foreach.origin;

import io.micronaut.context.annotation.EachBean;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Requires;

/**
 * Injects the origin by a type that the beans derived from it have too.
 */
@EachBean(Db.class)
@Requires(property = "factory.kind", value = "unqualified")
@Requires(missingProperty = "dbs")
public class DbName {

    private final HasName origin;

    DbName(@Parameter HasName origin) {
        this.origin = origin;
    }

    public HasName origin() {
        return origin;
    }
}
