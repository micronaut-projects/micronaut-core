package io.micronaut.inject.foreach.origin;

import io.micronaut.context.annotation.EachBean;
import io.micronaut.context.annotation.Parameter;

@EachBean(Db.class)
public class DbOperations implements HasName {

    private final Db db;

    DbOperations(@Parameter Db db) {
        this.db = db;
    }

    @Override
    public String name() {
        return db.name();
    }
}
