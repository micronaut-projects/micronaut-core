package io.micronaut.inject.foreach.origin;

import io.micronaut.aop.Introduction;
import io.micronaut.context.annotation.Type;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Introduction
@Type(DbInterceptor.class)
@Retention(RetentionPolicy.RUNTIME)
public @interface DbAdvice {
}
