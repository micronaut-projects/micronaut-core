package io.micronaut.inject.foreach.origin;

import io.micronaut.context.annotation.EachBean;

@EachBean(Db.class)
@DbAdvice
public interface DbSession extends HasName {

    String qualifier();
}
