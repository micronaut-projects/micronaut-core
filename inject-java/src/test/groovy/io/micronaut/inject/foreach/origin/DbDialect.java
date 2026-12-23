package io.micronaut.inject.foreach.origin;

import io.micronaut.context.annotation.EachBean;
import io.micronaut.context.annotation.Parameter;
import org.jspecify.annotations.Nullable;

@EachBean(Db.class)
public class DbDialect {

    private final Db db;
    private final Dialect dialect;

    DbDialect(@Parameter Db db, @Nullable @Parameter Dialect dialect) {
        this.db = db;
        this.dialect = dialect;
    }

    public Db db() {
        return db;
    }

    public Dialect dialect() {
        return dialect;
    }
}
